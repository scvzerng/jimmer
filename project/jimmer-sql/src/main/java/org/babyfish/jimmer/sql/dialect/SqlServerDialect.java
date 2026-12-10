package org.babyfish.jimmer.sql.dialect;

import org.babyfish.jimmer.sql.ast.SqlTimeUnit;
import org.babyfish.jimmer.sql.ast.impl.Ast;
import org.babyfish.jimmer.sql.ast.impl.query.ForUpdate;
import org.babyfish.jimmer.sql.ast.impl.render.AbstractSqlBuilder;
import org.babyfish.jimmer.sql.ast.query.LockMode;
import org.babyfish.jimmer.sql.ast.query.LockWait;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;

public class SqlServerDialect extends DefaultDialect {

    @Override
    public GeoSupport getGeoSupport() {
        return GeoSupports.SQL_SERVER;
    }

    @Override
    public boolean isTupleSupported() {
        return false;
    }

    @Override
    public boolean isDeletedAliasRequired() {
        return true;
    }

    @Override
    public DeleteJoin getDeleteJoin() {
        return new DeleteJoin(DeleteJoin.From.AS_JOIN);
    }

    @Override
    public boolean isUpdateAliasRequired() {
        return true;
    }

    @Override
    public String sqlType(Class<?> elementType) {
        if (elementType == String.class) {
            return "varchar";
        }
        if (elementType == UUID.class) {
            return "char(36)";
        }
        if (elementType == boolean.class) {
            return "boolean";
        }
        if (elementType == byte.class) {
            return "tinyint";
        }
        if (elementType == short.class) {
            return "smallint";
        }
        if (elementType == int.class) {
            return "int";
        }
        if (elementType == long.class) {
            return "bigint";
        }
        if (elementType == float.class) {
            return "float";
        }
        if (elementType == double.class) {
            return "real";
        }
        if (elementType == BigDecimal.class) {
            return "decimal";
        }
        if (elementType == java.sql.Date.class || elementType == LocalDate.class) {
            return "date";
        }
        if (elementType == java.sql.Time.class || elementType == LocalTime.class) {
            return "time";
        }
        if (elementType == OffsetTime.class) {
            return "datetime";
        }
        if (elementType == java.util.Date.class || elementType == java.sql.Timestamp.class) {
            return "datetime";
        }
        if (elementType == LocalDateTime.class) {
            return "datetime";
        }
        if (elementType == OffsetDateTime.class || elementType == ZonedDateTime.class) {
            return "datetime";
        }
        return null;
    }

    @Override
    public void paginate(PaginationContext ctx) {

        PaginationContext origin = ctx
                .origin();
        if (!ctx.hasOrderBy()) {
            origin.sql(" order by (select null)");
        }
        origin
                .sql(" offset ")
                .variable(ctx.getOffset())
                .sql(" rows fetch next ")
                .variable(ctx.getLimit())
                .sql(" rows only");
    }

    @Override
    public void renderLPad(
            AbstractSqlBuilder<?> builder,
            int currentPrecedence,
            Ast expression,
            Ast length,
            Ast padString
    ) {
        //right(replicate(padding, length) + expression, length)
        builder
                .sql("right(replicate(")
                .ast(padString, currentPrecedence)
                .sql(", ")
                .ast(length, currentPrecedence)
                .sql(") + ")
                .ast(expression, currentPrecedence)
                .sql(", ")
                .ast(length, currentPrecedence)
                .sql(")");
    }

    @Override
    public void renderRPad(
            AbstractSqlBuilder<?> builder,
            int currentPrecedence,
            Ast expression,
            Ast length,
            Ast padString
    ) {
        //left(expression + replicate(padding, length), length)
        builder.sql("left(")
                .ast(expression, currentPrecedence)
                .sql(" + replicate(")
                .ast(padString, currentPrecedence)
                .sql(", ")
                .ast(length, currentPrecedence)
                .sql("), ")
                .ast(length, currentPrecedence)
                .sql(")");
    }

    @Override
    public void renderPosition(
            AbstractSqlBuilder<?> builder,
            int currentPrecedence,
            Ast subStrAst,
            Ast expressionAst,
            @Nullable Ast startAst
    ) {
        builder.sql("charindex(")
                .ast(subStrAst, currentPrecedence)
                .sql(", ")
                .ast(expressionAst, currentPrecedence);
        if (startAst != null) {
            builder.sql(", ")
                    .ast(startAst, currentPrecedence);
        }
        builder.sql(")");
    }

    @Override
    public void renderTimeDiff(AbstractSqlBuilder<?> builder, int currentPrecedence, Ast expressionAst, Ast otherAst, SqlTimeUnit timeUnit) {
        String op;
        switch (timeUnit) {
            case NANOSECONDS:
                op = " * 1000000";
                break;
            case MICROSECONDS:
                op = " * 1000";
                break;
            case MILLISECONDS:
                op = "";
                break;
            case SECONDS:
                op = " / 1000";
                break;
            case MINUTES:
                op = " / 60000";
                break;
            case HOURS:
                op = " / 3600000";
                break;
            case DAYS:
                op = " / 86400000";
                break;
            case WEEKS:
                op = " / 86400000 / 7.0";
                break;
            case MONTHS:
                op = " / 86400000 / 30.44";
                break;
            case QUARTERS:
                op = " / 86400000 / 91.31";
                break;
            case YEARS:
                op = " / 86400000 / 365.24";
                break;
            case DECADES:
                op = " / 86400000 / 3652.4";
                break;
            case CENTURIES:
                op = " / 86400000 / 36524.0";
                break;
            default:
                throw new IllegalStateException(
                        "Time diff by unit \"" +
                                timeUnit +
                                "\" is not supported by \"" +
                                this.getClass().getName() +
                                "\""
                );
        }
        builder.sql("datediff(millisecond, ");
        builder.ast(expressionAst, 0);
        builder.sql(", ");
        builder.ast(otherAst, 0);
        builder.sql(")").sql(op);
    }

    @Override
    public InsertFromSelectRenderer getInsertFromSelectRenderer() {
        return InsertFromSelectRenderers.SQLSERVER;
    }

    /**
     * 支持「冲突列可空」的 upsert
     *
     * <p>SQL Server 的唯一索引<b>把 NULL 当成相等</b>（null not distinct），
     * 所以「唯一键冲突」在库侧成立；但 MERGE 的 ON 子句若写成 {@code a = b}，
     * 遇到 NULL 永远不成立 ⇒ 匹配不到 ⇒ 每次都走 insert 分支。
     * 渲染时对可空列用 NULL 安全比较 ⇒ 与库侧语义对齐 ⇒ 开关可以打开。</p>
     */
    @Override
    public boolean isUpsertWithNullableKeySupported() {
        return true;
    }

    @Override
    public void renderForUpdate(AbstractSqlBuilder<?> builder, ForUpdate forUpdate) {
        if (forUpdate.getLockMode() != LockMode.UPDATE) {
            throw new IllegalArgumentException("SqlServer only supports LockMode.UPDATE");
        }
        LockWait wait = forUpdate.getLockWait();
        if (wait == LockWait.DEFAULT) {
            builder.sql(" with(updlock, rowlock)");
        } else if (wait == LockWait.SKIP_LOCKED) {
            builder.sql(" with(updlock, rowlock, readpast)");
        } else {
            throw new IllegalArgumentException("SqlServer does not support " + wait);
        }
    }
}
