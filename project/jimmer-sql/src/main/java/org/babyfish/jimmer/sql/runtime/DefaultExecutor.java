package org.babyfish.jimmer.sql.runtime;

import org.babyfish.jimmer.meta.ImmutableProp;
import org.babyfish.jimmer.sql.collection.TypedList;
import org.babyfish.jimmer.sql.exception.ExecutionException;
import org.babyfish.jimmer.sql.meta.IdGenerator;
import org.babyfish.jimmer.sql.meta.impl.SequenceIdGenerator;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

public class DefaultExecutor implements Executor {

    public static final DefaultExecutor INSTANCE = new DefaultExecutor();

    DefaultExecutor() {
    }

    static void setParameters(
            PreparedStatement stmt,
            List<Object> variables,
            JSqlClientImplementor sqlClient
    ) throws Exception {
        ParameterIndex parameterIndex = new ParameterIndex();
        // 🚩 **先登记 OUT 参数，再绑输入值** ——
        //    驱动不允许「先把输入值绑上、再登记 OUT 参数」。
        int[] outPositions = outParameterPositions(variables);
        if (outPositions.length > 0) {
            if (!(stmt instanceof CallableStatement)) {
                throw new ExecutionException(
                        "The statement of an OUT bind parameter must be a CallableStatement"
                );
            }
            CallableStatement callableStatement = (CallableStatement) stmt;
            int outIndex = 0;
            for (Object variable : variables) {
                if (variable instanceof OutReturningPlaceholder) {
                    // 🚩 OUT 参数的类型由**列的 Java 类型**决定（Oracle 侧数值列是 NUMBER、
                    //    字符串列是 VARCHAR2）—— 登记后由驱动在执行完时回填。
                    callableStatement.registerOutParameter(
                            outPositions[outIndex++],
                            ((OutReturningPlaceholder) variable).jdbcType()
                    );
                }
            }
        }
        for (Object variable : variables) {
            if (variable instanceof OutReturningPlaceholder) {
                // 🚩 OUT 占位符在 SQL 里就是一个 `?` ——
                //    值不绑（由驱动回填），但必须占住参数位置，
                //    否则后面的输入参数会整体前移一位。
                parameterIndex.get();
            } else if (variable instanceof DbLiteral) {
                DbLiteral literal = (DbLiteral) variable;
                if (literal.getType() == GeoPoint.class) {
                    // 空间列的 null 由方言决定怎么绑 —— Oracle 的对象类型列要带类型名
                    sqlClient.getDialect().getGeoSupport().setNull(stmt, parameterIndex.get());
                } else {
                    literal.setParameter(
                            stmt,
                            parameterIndex,
                            sqlClient
                    );
                }
            } else if (variable instanceof TypedList<?>) {
                TypedList<?> typedList = (TypedList<?>) variable;
                stmt.setArray(
                        parameterIndex.get(),
                        stmt.getConnection().createArrayOf(typedList.getSqlElementType(), typedList.toArray())
                );
            } else if (variable instanceof GeoPoint) {
                // 空间点由方言决定绑什么：能吃驱动原生对象的库给原生对象，
                // 只能吃文本的库给 WKT 文本（占位符已由 Dialect.jdbcParameter 包成库侧函数）。
                stmt.setObject(
                        parameterIndex.get(),
                        sqlClient.getDialect().getGeoSupport().toJdbcValue(
                                (GeoPoint) variable,
                                stmt.getConnection()
                        )
                );
            } else {
                stmt.setObject(parameterIndex.get(), variable);
            }
        }
    }

    /**
     * The JDBC positions (1-based) of the OUT bind parameters of the given
     * variable list, in the order in which they appear.
     *
     * <p>Every variable occupies exactly one bind position, so the position of
     * a variable is simply its index plus one.</p>
     */
    public static int[] outParameterPositions(List<Object> variables) {
        ParameterIndex parameterIndex = new ParameterIndex();
        List<Integer> positions = new ArrayList<>();
        for (Object variable : variables) {
            int position = parameterIndex.get();
            if (variable instanceof OutReturningPlaceholder) {
                positions.add(position);
            }
        }
        int[] result = new int[positions.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = positions.get(i);
        }
        return result;
    }

    @Override
    public <R> R execute(@NotNull Args<R> args) {
        String sql = args.sql;
        List<Object> variables = args.variables;
        JSqlClientImplementor sqlClient = args.sqlClient;
        try (PreparedStatement stmt = args.statementFactory != null ?
                args.statementFactory.preparedStatement(args.con, sql) :
                args.con.prepareStatement(sql)
        ) {
            setParameters(stmt, variables, sqlClient);
            return args.block.apply(stmt, args);
        } catch (Exception ex) {
            throw translate(args, ex);
        }
    }

    @SuppressWarnings("unchecked")
    static RuntimeException translate(Args<?> args, Exception ex) {
        ExceptionTranslator<Exception> exceptionTranslator =
                (ExceptionTranslator<Exception>) args.getExceptionTranslator();
        Exception translatedException;
        if (exceptionTranslator == null) {
            translatedException = ex;
        } else {
            translatedException = exceptionTranslator.translate(ex, args);
        }
        if (translatedException instanceof RuntimeException) {
            return (RuntimeException) translatedException;
        }
        return new ExecutionException(
                "Cannot execute SQL statement: " +
                        args.sql +
                        ", variables: " +
                        args.variables,
                translatedException
        );
    }

    @Override
    public BatchContext executeBatch(
            @NotNull Connection con,
            @NotNull String sql,
            @Nullable ImmutableProp generatedIdProp,
            @NotNull ExecutionPurpose purpose,
            @NotNull JSqlClientImplementor sqlClient,
            boolean constraintViolationTranslatable
    ) {
        return new BatchContextImpl(
                con,
                sql,
                generatedIdProp,
                purpose,
                ExecutorContext.create(sqlClient),
                sqlClient,
                constraintViolationTranslatable
        );
    }

    private static class BatchContextImpl implements BatchContext {

        private static final Object[] EMPTY_GENERATED_IDS = new Object[0];

        private final Savepoint savepoint;

        private final String sql;

        private final PreparedStatement statement;

        @Nullable
        private final ImmutableProp generatedIdProp;

        private final ExecutionPurpose purpose;

        private final ExecutorContext executorContext;

        private final JSqlClientImplementor sqlClient;

        private int batchCount;

        private List<Runnable> executedListeners;

        BatchContextImpl(
                Connection con,
                String sql,
                @Nullable ImmutableProp generatedIdProp,
                ExecutionPurpose purpose,
                ExecutorContext executorContext,
                JSqlClientImplementor sqlClient,
                boolean constraintViolationTranslatable
        ) {
            savepoint = constraintViolationTranslatable ? SavepointManager.setIfNeeded(con, sqlClient) : null;
            PreparedStatement statement;
            try {
                if (generatedIdProp != null) {
                    IdGenerator idGenerator = sqlClient
                            .getGeneratorContext()
                            .getIdGenerator(generatedIdProp.getDeclaringType());
                    if (idGenerator instanceof SequenceIdGenerator) {
                        statement = con.prepareStatement(sql, new int[]{1});
                    } else {
                        statement = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                    }
                } else {
                    statement = con.prepareStatement(sql);
                }
            } catch (SQLException ex) {
                throw new ExecutionException(
                        "Cannot create the batch SQL statement: " + sql,
                        ex
                );
            }
            this.purpose = purpose;
            this.executorContext = executorContext;
            this.sql = sql;
            this.statement = statement;
            this.generatedIdProp = generatedIdProp;
            this.sqlClient = sqlClient;
        }

        @Override
        public JSqlClientImplementor sqlClient() {
            return sqlClient;
        }

        @Override
        public String sql() {
            return sql;
        }

        @Override
        public ExecutionPurpose purpose() {
            return purpose;
        }

        @Override
        public ExecutorContext ctx() {
            return executorContext;
        }

        @Override
        public void add(List<Object> variables) {
            try {
                setParameters(statement, variables, sqlClient);
                statement.addBatch();
                batchCount++;
            } catch (Exception ex) {
                throw new ExecutionException(
                        "Cannot add batch into the batch SQL statement: " +
                        sql +
                        ", variables: " +
                        variables,
                        ex
                );
            }
        }

        @Override
        public int[] execute(BiFunction<SQLException, ExceptionTranslator.Args, Exception> exceptionTranslator) {
            try {
                return statement.executeBatch();
            } catch (SQLException ex) {
                SavepointManager.rollback(statement::getConnection, savepoint);
                if (exceptionTranslator != null) {
                    Exception translatedException = exceptionTranslator.apply(ex, this);
                    if (translatedException != null) {
                        throwException(translatedException);
                    }
                } else {
                    ExceptionTranslator<Exception> defaultExceptionTranslator =
                            sqlClient.getExceptionTranslator();
                    if (defaultExceptionTranslator != null) {
                        Exception translatedException = defaultExceptionTranslator.translate(ex, this);
                        if (translatedException != null) {
                            throwException(translatedException);
                        }
                    }
                }
                throwException(ex);
                throw new AssertionError("Internal bug");
            }
        }

        private void throwException(Exception ex) {
            if (ex instanceof RuntimeException) {
                throw (RuntimeException) ex;
            }
            throw new ExecutionException(
                    "Cannot execute the batch SQL statement: " + sql,
                    ex
            );
        }

        @Override
        public Object[] generatedIds() {
            if (generatedIdProp == null) {
                return EMPTY_GENERATED_IDS;
            }
            Object[] ids = new Object[batchCount];
            int index = 0;
            Reader<?> idReader = sqlClient.getReader(generatedIdProp);
            try (ResultSet rs = statement.getGeneratedKeys()) {
                while (rs.next()) {
                    if (index == batchCount) {
                        throw new ExecutionException(
                                "Too many generated ids for batch SQL statement: " + sql
                        );
                    }
                    Object id = idReader.read(rs, new Reader.Context(null, sqlClient));
                    ids[index++] = id;
                }
            } catch (Exception ex) {
                throw new ExecutionException(
                        "Cannot get generated ids for batch SQL statement: " + sql,
                        ex
                );
            }
            return ids;
        }

        @Override
        public void addExecutedListener(Runnable listener) {
            if (listener == null) {
                return;
            }
            List<Runnable> listeners = executedListeners;
            if (listeners == null) {
                executedListeners = listeners = new ArrayList<>();
            }
            listeners.add(listener);
        }

        @Override
        public void close() {
            try {
                try {
                    SavepointManager.release(statement::getConnection, savepoint);
                } finally {
                    statement.close();
                }
            } catch (SQLException ex) {
                throw new ExecutionException(
                        "Cannot execute the batch SQL statement: " + sql,
                        ex
                );
            } finally {
                List<Runnable> listeners = executedListeners;
                if (listeners != null) {
                    for (Runnable runnable : listeners) {
                        runnable.run();
                    }
                }
            }
        }
    }
}
