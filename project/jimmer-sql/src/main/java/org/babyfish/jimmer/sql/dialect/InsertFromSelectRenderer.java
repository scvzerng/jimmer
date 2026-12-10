package org.babyfish.jimmer.sql.dialect;

/**
 * Renders a native insert/upsert-from-select statement for a dialect.
 */
public interface InsertFromSelectRenderer {

    /**
     * Whether this renderer can preserve all semantics described by {@code ctx}.
     */
    boolean isSupported(InsertFromSelectContext ctx);

    /**
     * Whether the native statement exposes enough change images for precise
     * transaction-trigger events.
     */
    default boolean isTransactionTriggerSupported(InsertFromSelectContext ctx) {
        return false;
    }

    void render(InsertFromSelectContext ctx);

    /**
     * 渲染出来的语句是否包含<b>多条 SQL</b>（第一条不产生结果集）。
     *
     * <p>为 true 时，取值路径不能用 {@code executeQuery()}
     * （它要求第一条语句就产生结果集），要用 {@code execute()} + {@code getMoreResults()}。
     * 目前只有 MySQL 的 upsert-returning 会这样 —— 它没有 {@code RETURNING}，
     * 靠「upsert; select」把值取回来。</p>
     */
    default boolean isMultiStatement() {
        return false;
    }

    /**
     * 渲染时目标表是否参与别名。
     *
     * <p>MySQL 的 {@code insert … on duplicate key update} 不支持目标表别名
     * （实测 {@code v = tb_2_.v + 1} 报 ERROR 1054；表名限定与不限定都合法），
     * 所以它的渲染器声明「不要别名」，update 赋值的右值按不带表前缀的形态渲染。</p>
     */
    default boolean isTargetAliasEnabled() {
        return true;
    }
}
