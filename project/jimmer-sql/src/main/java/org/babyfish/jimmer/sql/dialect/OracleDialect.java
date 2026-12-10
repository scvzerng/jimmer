package org.babyfish.jimmer.sql.dialect;

import org.babyfish.jimmer.sql.ast.SqlTimeUnit;
import org.babyfish.jimmer.sql.ast.impl.Ast;
import org.babyfish.jimmer.sql.ast.impl.query.ForUpdate;
import org.babyfish.jimmer.sql.ast.impl.render.AbstractSqlBuilder;
import org.babyfish.jimmer.sql.ast.query.LockMode;
import org.babyfish.jimmer.sql.ast.query.LockWait;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.*;
import java.util.UUID;
import java.util.function.IntSupplier;

public class OracleDialect extends DefaultDialect {

    public static final String OPTIMIZE_CORE_ROW_NUMBER_ALIAS = "optimize_rn__";

    @Override
    public GeoSupport getGeoSupport() {
        return GeoSupports.ORACLE;
    }

    @Override
    public void paginate(PaginationContext ctx) {
        long offset = ctx.getOffset();
        int limit = ctx.getLimit();
        PaginationContext origin = ctx.origin();
        // 🚩 **Oracle 12c+ 的 `offset ... rows fetch next ... rows only`** ——
        //    它**直接改写原查询、不套内联视图**。
        //
        //    旧形态 `select core__.* from (<origin>) core__ where rownum <= ?` 会炸：
        //    内联视图里常常有**重名列**（关联 fetch 时每张表各带一个 id），
        //    Oracle 对内联视图的**重名列**直接报
        //    `ORA-00918: id: column ambiguously specified`
        //    —— `select *` 也一样（展开时仍按名字解析）。
        //
        //    ⇒ 分页必须走「不套视图」的形态（与 SqlServerDialect 一样）。
        //
        // 🚩 **没有 ORDER BY 时不要补 `order by (select null)`** ——
        //    ① Oracle 的 `offset/fetch` **不要求** ORDER BY
        //       （19c SQL Language Reference：row_limiting_clause 的 offset 子句可选，
        //        ORDER BY 非强制）；
        //    ② 补了反而会炸：聚合查询（count/sum，无 group by）带 `order by (select null)`
        //       会报 **`ORA-00937: 不是单组分组函数`** ——
        //       标量子查询不是聚合的一部分、也不在 group by 里。
        //    （`order by 0` 也不行 ⇒ ORA-01785。）
        //    ⇒ 无排序时的分页顺序本来就是未定义的（官方原文：
        //    “If you do not use an ORDER BY clause, the result set ...
        //    will typically have the order in which the records were inserted”）。
        origin
                .sql(" offset ")
                .variable(offset)
                .sql(" rows fetch next ")
                .variable(limit)
                .sql(" rows only");
    }

    @Override
    public String getSelectIdFromSequenceSql(String sequenceName) {
        return "select " + sequenceName + ".nextval from dual";
    }

    @Nullable
    @Override
    public String getOffsetOptimizationNumField() {
        return "ROWNUM";
    }

    @Override
    public boolean isTupleComparisonSupported() {
        return false;
    }

    @Override
    public boolean isMultiInsertionSupported() {
        return false;
    }

    @Override
    public @Nullable String getConstantTableName() {
        return "dual";
    }

    @Override
    public String sqlType(Class<?> elementType) {
        if (elementType == String.class) {
            return "varchar2";
        }
        if (elementType == UUID.class) {
            return "char(36)";
        }
        if (elementType == boolean.class) {
            return "number";
        }
        if (elementType == byte.class) {
            return "number";
        }
        if (elementType == short.class) {
            return "number";
        }
        if (elementType == int.class) {
            return "number";
        }
        if (elementType == long.class) {
            return "number";
        }
        if (elementType == float.class) {
            return "binary_float";
        }
        if (elementType == double.class) {
            return "binary_double";
        }
        if (elementType == BigDecimal.class) {
            return "number";
        }
        if (elementType == java.sql.Date.class || elementType == LocalDate.class) {
            return "date";
        }
        if (elementType == java.sql.Time.class || elementType == LocalTime.class) {
            return "timestamp with time zone";
        }
        if (elementType == OffsetTime.class) {
            return "timestamp with time zone";
        }
        if (elementType == java.util.Date.class || elementType == java.sql.Timestamp.class) {
            return "timestamp";
        }
        if (elementType == LocalDateTime.class) {
            return "timestamp";
        }
        if (elementType == OffsetDateTime.class || elementType == ZonedDateTime.class) {
            return "timestamp with time zone";
        }
        return null;
    }

    /**
     * null 参数的 JDBC 类型。
     *
     * <p>🚩 <b>Oracle 没有 BOOLEAN 类型</b> —— 布尔列在 Oracle 上是 {@code NUMBER}（存 0/1），
     * 见 {@link #sqlType(Class)} 里 {@code boolean → "number"} 的映射。
     * 但 JDBC 的 {@link java.sql.Types#BOOLEAN} 传给 Oracle 驱动会报：
     * <ul>
     *     <li>{@code setNull(i, Types.BOOLEAN)} ⇒ {@code ORA-17004 无效的列类型: 16}
     *         （19c / 26ai 实测都一样）</li>
     *     <li>{@code setObject(i, Boolean.TRUE)} ⇒ 驱动会转成 1/0，**没问题**</li>
     * </ul>
     * ⇒ 所以只有「<b>值为 null 的布尔参数</b>」会炸：默认映射是 {@code Types.BOOLEAN}，
     * 而列是 NUMBER ⇒ 类型不匹配 ⇒ {@code ORA-00932 数据类型不一致: 应为 NUMBER, 但却获得 BOOLEAN}。
     *
     * <p>⇒ 这里把 {@code Boolean} 的 null 参数类型改成 {@link java.sql.Types#NUMERIC}，
     * 与列的实际类型对齐。
     * （非 null 的布尔参数走 {@code setObject}，驱动能处理 ⇒ 不受影响。）</p>
     */
    @Override
    public int resolveJdbcType(Class<?> sqlType) {
        if (sqlType == boolean.class || sqlType == Boolean.class) {
            return Types.NUMERIC;
        }
        return super.resolveJdbcType(sqlType);
    }

    @Override
    public String transCacheOperatorTableDDL() {
        return "create table JIMMER_TRANS_CACHE_OPERATOR(\n" +
                "\tID number generated always as identity,\n" +
                "\tIMMUTABLE_TYPE varchar2(128),\n" +
                "\tIMMUTABLE_PROP varchar2(128),\n" +
                "\tCACHE_KEY varchar2(64) not null,\n" +
                "\tREASON varchar2(32)\n" +
                ")";
    }

    @Override
    public void renderPosition(
            AbstractSqlBuilder<?> builder,
            int currentPrecedence,
            Ast subStrAst,
            Ast expressionAst,
            @Nullable Ast startAst
    ) {
        builder.sql("instr(")
                .ast(expressionAst, currentPrecedence)
                .sql(", ")
                .ast(subStrAst, currentPrecedence);
        if (startAst != null) {
            builder.sql(", ")
                    .ast(startAst, currentPrecedence);
        }
        builder.sql(")");
    }

    @Override
    public void renderLeft(
            AbstractSqlBuilder<?> builder,
            int currentPrecedence,
            Ast expressionAst,
            Ast lengthAst
    ) {
        // case
        //     when lengthAst <= 0 then ''
        //     when lengthAst >= length(expressionAst) then expressionAst
        //     else substring(1, lengthAst)
        // end
        builder.sql("case when ")
                .ast(lengthAst, currentPrecedence)
                .sql(" <= 0 then '' ")
                .sql("when ")
                .ast(lengthAst, currentPrecedence)
                .sql(" >= length(")
                .ast(expressionAst, currentPrecedence)
                .sql(") then ")
                .ast(expressionAst, currentPrecedence)
                .sql(" else substring(1, ")
                .ast(lengthAst, currentPrecedence)
                .sql(") end");
    }

    @Override
    public void renderRight(
            AbstractSqlBuilder<?> builder,
            int currentPrecedence,
            Ast expressionAst,
            Ast lengthAst
    ) {
        // case
        //     when lengthAst <= 0 then ''
        //     when lengthAst >= length(expressionAst) then expressionAst
        //     else substring(1, -lengthAst)
        // end
        builder.sql("case when ")
                .ast(lengthAst, currentPrecedence)
                .sql(" <= 0 then '' ")
                .sql("when ")
                .ast(lengthAst, currentPrecedence)
                .sql(" >= length(")
                .ast(expressionAst, currentPrecedence)
                .sql(") then ")
                .ast(expressionAst, currentPrecedence)
                .sql(" else substring(1, -")
                .ast(lengthAst, currentPrecedence)
                .sql(") end");
    }

    @Override
    public void renderSubString(AbstractSqlBuilder<?> builder, int currentPrecedence, Ast expressionAst, Ast startAst, @Nullable Ast lengthAst) {
        builder.sql("substr(")
                .ast(expressionAst, currentPrecedence)
                .sql(", ")
                .ast(startAst, currentPrecedence);
        if (lengthAst != null) {
            builder.sql(", ")
                    .ast(lengthAst, currentPrecedence);
        }
        builder.sql(")");
    }

    @Override
    public void renderTimePlus(
            AbstractSqlBuilder<?> builder,
            int currentPrecedence,
            Ast expressionAst,
            Ast valueAst,
            SqlTimeUnit timeUnit
    ) {
        builder.ast(expressionAst, currentPrecedence);
        builder.sql(" + ");
        switch (timeUnit) {
            case NANOSECONDS:
                builder.sql("numtodsinterval(");
                builder.ast(valueAst, 0);
                builder.sql(" / 1000000000, 'second')");
                break;
            case MICROSECONDS:
                builder.sql("numtodsinterval(");
                builder.ast(valueAst, 0);
                builder.sql(" / 1000000, 'second')");
                break;
            case MILLISECONDS:
                builder.sql("numtodsinterval(");
                builder.ast(valueAst, 0);
                builder.sql(" / 1000, 'second')");
                break;
            case SECONDS:
                builder.sql("numtodsinterval(");
                builder.ast(valueAst, 0);
                builder.sql(", 'second')");
                break;
            case MINUTES:
                builder.sql("numtodsinterval(");
                builder.ast(valueAst, 0);
                builder.sql(", 'minute')");
                break;
            case HOURS:
                builder.sql("numtodsinterval(");
                builder.ast(valueAst, 0);
                builder.sql(", 'hour')");
                break;
            case DAYS:
                builder.ast(valueAst, 0);
                break;
            case WEEKS:
                builder.ast(valueAst, 0);
                builder.sql(" * 7");
                break;
            case MONTHS:
                builder.sql("numtoyminterval(");
                builder.ast(valueAst, 0);
                builder.sql(", 'month')");
                break;
            case QUARTERS:
                builder.sql("numtoyminterval(");
                builder.ast(valueAst, 0);
                builder.sql(" * 3, 'month')");
                break;
            case YEARS:
                builder.sql("numtoyminterval(");
                builder.ast(valueAst, 0);
                builder.sql(", 'year')");
                break;
            case DECADES:
                builder.sql("numtoyminterval(");
                builder.ast(valueAst, 0);
                builder.sql(" * 10, 'year')");
                break;
            case CENTURIES:
                builder.sql("numtoyminterval(");
                builder.ast(valueAst, 0);
                builder.sql(" * 100, 'year')");
                break;
            default:
                throw new IllegalStateException(
                        "Time plus/minus by unit \"" +
                                timeUnit +
                                "\" is not supported by \"" +
                                this.getClass().getName() +
                                "\""
                );
        }
    }

    @Override
    public InsertFromSelectRenderer getInsertFromSelectRenderer() {
        return InsertFromSelectRenderers.ORACLE;
    }

    /**
     * 支持「冲突列可空」的 upsert
     *
     * <p>Oracle 的唯一索引把 NULL 当成相等（null not distinct），
     * 与 SqlServer 一样 ⇒ 渲染时对可空冲突列用 NULL 安全比较。</p>
     */
    @Override
    public boolean isUpsertWithNullableKeySupported() {
        return true;
    }

    @Override
    public void renderForUpdate(AbstractSqlBuilder<?> builder, ForUpdate forUpdate) {
        if (forUpdate.getLockMode() != LockMode.UPDATE) {
            throw new IllegalArgumentException(
                    "Oracle only supports LockMode.UPDATE"
            );
        }
        builder.sql(" for update");
        LockWait wait = forUpdate.getLockWait();
        if (wait == LockWait.NO_WAIT) {
            builder.sql(" nowait");
        } else if (wait == LockWait.SKIP_LOCKED) {
            builder.sql(" skip locked");
        } else if (wait instanceof IntSupplier) {
            IntSupplier supplier = (IntSupplier) wait;
            int seconds = supplier.getAsInt();
            builder.sql(" wait ").sql(Integer.toString(seconds));
        }
    }
}
