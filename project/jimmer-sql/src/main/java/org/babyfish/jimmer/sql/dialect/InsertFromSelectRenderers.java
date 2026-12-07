package org.babyfish.jimmer.sql.dialect;

import org.babyfish.jimmer.sql.ast.impl.render.AbstractSqlBuilder;

final class InsertFromSelectRenderers {

    static final InsertFromSelectRenderer DEFAULT = new DefaultRenderer();

    static final InsertFromSelectRenderer H2 = new H2Renderer();

    static final InsertFromSelectRenderer POSTGRES = new ConflictClauseRenderer(true, false);

    static final InsertFromSelectRenderer SQLITE = new ConflictClauseRenderer(false, true);

    static final InsertFromSelectRenderer MYSQL = new MySqlRenderer();

    static final InsertFromSelectRenderer SQLSERVER = new SqlServerRenderer();

    static final InsertFromSelectRenderer ORACLE = new OracleRenderer();

    private InsertFromSelectRenderers() {
    }

    private static void renderInsertHead(InsertFromSelectContext ctx, boolean aliasTarget) {
        ctx.sql("insert into ").appendTableName();
        if (aliasTarget) {
            ctx.sql(" as ").appendTargetAlias();
        }
        ctx.enter(AbstractSqlBuilder.ScopeType.TUPLE)
                .appendInsertColumns()
                .leave()
                .sql(" ");
    }

    private static void renderStrictInsert(InsertFromSelectContext ctx) {
        renderStrictInsert(ctx, true);
    }

    private static void renderStrictInsert(InsertFromSelectContext ctx, boolean appendReturning) {
        renderInsertHead(ctx, false);
        ctx.appendSourceSelect();
        if (appendReturning && ctx.hasReturning()) {
            ctx.sql(" returning ").appendReturning();
        }
    }

    private static class DefaultRenderer implements InsertFromSelectRenderer {

        @Override
        public boolean isSupported(InsertFromSelectContext ctx) {
            return ctx.getMode() == InsertFromSelectMode.INSERT && !ctx.hasReturning();
        }

        @Override
        public void render(InsertFromSelectContext ctx) {
            renderStrictInsert(ctx);
        }
    }

    private static class ConflictClauseRenderer implements InsertFromSelectRenderer {

        private final boolean returningSupported;

        private final boolean wrapSourceWithWhere;

        private ConflictClauseRenderer(boolean returningSupported, boolean wrapSourceWithWhere) {
            this.returningSupported = returningSupported;
            this.wrapSourceWithWhere = wrapSourceWithWhere;
        }

        @Override
        public boolean isSupported(InsertFromSelectContext ctx) {
            if (ctx.hasReturning() && !returningSupported) {
                return false;
            }
            if (ctx.getMode() != InsertFromSelectMode.INSERT &&
                    !ctx.isNullableConflictTargetSupported()) {
                return false;
            }
            return ctx.getMode() != InsertFromSelectMode.UPSERT ||
                    ctx.isUpdateExpressionAliasingSupported();
        }

        @Override
        public void render(InsertFromSelectContext ctx) {
            if (ctx.getMode() == InsertFromSelectMode.INSERT) {
                renderStrictInsert(ctx);
                return;
            }
            renderInsertHead(ctx, true);
            if (wrapSourceWithWhere) {
                ctx.sql("select * from ")
                        .enter(AbstractSqlBuilder.ScopeType.SUB_QUERY)
                        .appendSourceSelect()
                        .leave()
                        .sql(" where true");
            } else {
                ctx.appendSourceSelect();
            }
            ctx.sql(" on conflict")
                    .enter(AbstractSqlBuilder.ScopeType.TUPLE)
                    .appendConflictColumns()
                    .leave();
            if (ctx.hasConflictPredicate()) {
                ctx.sql(" where ").appendConflictPredicate(false);
            }
            if (ctx.getMode() == InsertFromSelectMode.INSERT_IF_ABSENT) {
                ctx.sql(" do nothing");
            } else {
                ctx.sql(" do update set ").enter(AbstractSqlBuilder.ScopeType.COMMA);
                if (ctx.hasUpdateAssignments()) {
                    ctx.appendUpdateAssignments(false, "excluded.", "");
                } else {
                    ctx.separator().appendFakeUpdateAssignment(false, true);
                }
                ctx.leave();
                if (ctx.hasUpdatePredicates()) {
                    ctx.sql(" where ")
                            .enter(AbstractSqlBuilder.ScopeType.AND)
                            .appendUpdatePredicates("excluded.", "")
                            .leave();
                }
            }
            if (ctx.hasReturning()) {
                ctx.sql(" returning ").appendReturning();
            }
        }
    }

    private static class H2Renderer implements InsertFromSelectRenderer {

        @Override
        public boolean isSupported(InsertFromSelectContext ctx) {
            return ctx.getMode() == InsertFromSelectMode.INSERT ||
                    ctx.isNullableConflictTargetSupported();
        }

        @Override
        public void render(InsertFromSelectContext ctx) {
            if (ctx.hasReturning()) {
                ctx.sql("select ").appendReturning().sql(" from final table (");
            }
            if (ctx.getMode() == InsertFromSelectMode.INSERT) {
                renderStrictInsert(ctx, false);
            } else {
                renderMerge(ctx);
            }
            if (ctx.hasReturning()) {
                ctx.sql(")");
            }
        }

        private void renderMerge(InsertFromSelectContext ctx) {
            ctx.sql("merge into ")
                    .appendTableName()
                    .sql(" ")
                    .appendTargetAlias()
                    .sql(" using ")
                    .appendSourceTable()
                    .sql(" on ")
                    .enter(AbstractSqlBuilder.ScopeType.AND)
                    .appendConflictCondition();
            if (ctx.hasConflictPredicate()) {
                ctx.separator().appendConflictPredicate(true);
            }
            ctx.leave();
            if (ctx.getMode() == InsertFromSelectMode.UPSERT) {
                ctx.sql(" when matched");
                if (ctx.hasUpdatePredicates()) {
                    ctx.sql(" and ")
                            .enter(AbstractSqlBuilder.ScopeType.AND)
                            .appendUpdatePredicates(null, null)
                            .leave();
                }
                ctx.sql(" then update set ").enter(AbstractSqlBuilder.ScopeType.COMMA);
                if (ctx.hasUpdateAssignments()) {
                    ctx.appendUpdateAssignments(true, null, null);
                } else {
                    ctx.separator().appendFakeUpdateAssignment(true, true);
                }
                ctx.leave();
            }
            ctx.sql(" when not matched then insert")
                    .enter(AbstractSqlBuilder.ScopeType.TUPLE)
                    .appendInsertColumns()
                    .leave()
                    .enter(AbstractSqlBuilder.ScopeType.VALUES)
                    .enter(AbstractSqlBuilder.ScopeType.TUPLE)
                    .appendInsertValues()
                    .leave()
                    .leave();
        }
    }

    private static class MySqlRenderer implements InsertFromSelectRenderer {        @Override
        public boolean isSupported(InsertFromSelectContext ctx) {
            if (ctx.hasReturning()) {
                return false;
            }
            if (ctx.hasConflictPredicate()) {
                return false;
            }
            switch (ctx.getMode()) {
                case INSERT:
                    return true;
                case INSERT_IF_ABSENT:
                    return false;
                case UPSERT:
                    return ctx.isNullableConflictTargetSupported() &&
                            ctx.isSimpleInsertedValueUpdate() &&
                            ctx.isConflictTargetUnambiguous();
                default:
                    return false;
            }
        }

        @Override
        public void render(InsertFromSelectContext ctx) {
            if (ctx.getMode() == InsertFromSelectMode.INSERT) {
                renderStrictInsert(ctx);
                return;
            }
            renderInsertHead(ctx, false);
            ctx.appendSourceSelect()
                    .sql(" on duplicate key update ")
                    .enter(AbstractSqlBuilder.ScopeType.COMMA);
            if (ctx.hasUpdateAssignments()) {
                ctx.appendUpdateAssignments(false, "values(", ")");
            } else {
                ctx.separator().appendFakeUpdateAssignment(false, false);
            }
            ctx.leave();
        }
    }

    /**
     * SQL Server 的 upsert —— 原生 {@code MERGE}
     *
     * <p>一条语句完成「按冲突键定位 → 命中就更新 → 没命中就插入」，
     * 并用 {@code OUTPUT} 把改完的行返回 ⇒ 原子性由数据库保证。</p>
     *
     * <p>🚩 MERGE 语句必须以分号结束 —— 不加分号 SqlServer 直接报错
     * 「A MERGE statement must be terminated by a semi-colon.」</p>
     */
    private static class SqlServerRenderer implements InsertFromSelectRenderer {

        @Override
        public boolean isSupported(InsertFromSelectContext ctx) {
            if (ctx.getMode() == InsertFromSelectMode.INSERT) {
                return DEFAULT.isSupported(ctx);
            }
            return ctx.isNullableConflictTargetSupported();
        }

        @Override
        public void render(InsertFromSelectContext ctx) {
            if (ctx.getMode() == InsertFromSelectMode.INSERT) {
                DEFAULT.render(ctx);
                return;
            }
            ctx.sql("merge into ")
                    .appendTableName()
                    .sql(" ")
                    .appendTargetAlias()
                    .sql(" using ")
                    .appendSourceTable()
                    .sql(" on ")
                    .enter(AbstractSqlBuilder.ScopeType.AND)
                    .appendConflictCondition();
            if (ctx.hasConflictPredicate()) {
                ctx.separator().appendConflictPredicate(true);
            }
            ctx.leave();
            if (ctx.getMode() == InsertFromSelectMode.UPSERT) {
                ctx.sql(" when matched");
                if (ctx.hasUpdatePredicates()) {
                    ctx.sql(" and ")
                            .enter(AbstractSqlBuilder.ScopeType.AND)
                            .appendUpdatePredicates(null, null)
                            .leave();
                }
                ctx.sql(" then update set ").enter(AbstractSqlBuilder.ScopeType.COMMA);
                if (ctx.hasUpdateAssignments()) {
                    ctx.appendUpdateAssignments(true, null, null);
                } else {
                    ctx.separator().appendFakeUpdateAssignment(true, true);
                }
                ctx.leave();
            }
            ctx.sql(" when not matched then insert")
                    .enter(AbstractSqlBuilder.ScopeType.TUPLE)
                    .appendInsertColumns()
                    .leave()
                    .enter(AbstractSqlBuilder.ScopeType.VALUES)
                    .enter(AbstractSqlBuilder.ScopeType.TUPLE)
                    .appendInsertValues()
                    .leave()
                    .leave();
            if (ctx.hasReturning()) {
                ctx.sql(" output ").appendReturning("inserted.");
            }
            // 🚩 SqlServer 的 MERGE 必须以分号结束
            ctx.sql(";");
        }
    }

    /**
     * Oracle 的 upsert —— 原生 {@code MERGE}
     *
     * <p>🚩 source 子查询要把列名写进 select 列表（{@code select ? as C1 from dual}）——
     * Oracle 的 USING 不支持「派生表 + 列别名列表」，而 ON 子句必须按列名引用 source 的列。</p>
     *
     * <p>🚩 ON 子句要加括号 —— Oracle 的 MERGE 要求 {@code on (条件)}。</p>
     *
     * <p>🚩 Oracle 的 MERGE 不支持 RETURNING 结果集 ⇒ 带 returning 时退回物化计划。</p>
     */
    private static class OracleRenderer implements InsertFromSelectRenderer {

        @Override
        public boolean isSupported(InsertFromSelectContext ctx) {
            if (ctx.getMode() == InsertFromSelectMode.INSERT) {
                return DEFAULT.isSupported(ctx);
            }
            if (ctx.hasReturning()) {
                return false;
            }
            return ctx.isNullableConflictTargetSupported();
        }

        @Override
        public void render(InsertFromSelectContext ctx) {
            if (ctx.getMode() == InsertFromSelectMode.INSERT) {
                DEFAULT.render(ctx);
                return;
            }
            ctx.sql("merge into ")
                    .appendTableName()
                    .sql(" ")
                    .appendTargetAlias()
                    .sql(" using ")
                    .appendSourceSelect()
                    .sql(" tb_2_ on (")
                    .enter(AbstractSqlBuilder.ScopeType.AND)
                    .appendConflictCondition();
            if (ctx.hasConflictPredicate()) {
                ctx.separator().appendConflictPredicate(true);
            }
            ctx.leave();
            ctx.sql(")");
            if (ctx.getMode() == InsertFromSelectMode.UPSERT) {
                ctx.sql(" when matched");
                if (ctx.hasUpdatePredicates()) {
                    ctx.sql(" and ")
                            .enter(AbstractSqlBuilder.ScopeType.AND)
                            .appendUpdatePredicates(null, null)
                            .leave();
                }
                ctx.sql(" then update set ").enter(AbstractSqlBuilder.ScopeType.COMMA);
                if (ctx.hasUpdateAssignments()) {
                    ctx.appendUpdateAssignments(true, null, null);
                } else {
                    ctx.separator().appendFakeUpdateAssignment(true, true);
                }
                ctx.leave();
            }
            ctx.sql(" when not matched then insert")
                    .enter(AbstractSqlBuilder.ScopeType.TUPLE)
                    .appendInsertColumns()
                    .leave()
                    .enter(AbstractSqlBuilder.ScopeType.VALUES)
                    .enter(AbstractSqlBuilder.ScopeType.TUPLE)
                    .appendInsertValues()
                    .leave()
                    .leave();
        }
    }
}
