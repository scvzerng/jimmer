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
                    // 🚩 PG / SQLite：左值不能带别名（SET target columns cannot be qualified），
                    //    右值必须带（否则与 excluded 伪表同名列歧义）
                    ctx.appendUpdateAssignments(false, true, "excluded.", "");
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
                    ctx.appendUpdateAssignments(true, true, null, null);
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
            if (ctx.hasConflictPredicate()) {
                return false;
            }
            switch (ctx.getMode()) {
                case INSERT:
                    // MySQL 没有 RETURNING —— 带 returning 的 insert 交回物化计划
                    return !ctx.hasReturning();
                case INSERT_IF_ABSENT:
                    return false;
                case UPSERT:
                    if (ctx.hasReturning()) {
                        // 🚩 **带 returning 时走「多语句 upsert + select」** ——
                        //    MySQL 没有 RETURNING，也没有 MERGE / 匿名块，
                        //    所以同一条 SQL 里再接一条 select 把刚写的值取回来
                        //    （冲突判定仍靠唯一索引，可空键列由 DDL 侧的函数索引兜住）。
                        return true;
                    }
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
                // 🚩 MySQL 的 `on duplicate key update` 不支持目标表别名 ⇒ 两侧都传 false
                ctx.appendUpdateAssignments(false, false, "values(", ")");
            } else {
                ctx.separator().appendFakeUpdateAssignment(false, false);
            }
            ctx.leave();
            if (ctx.hasReturning()) {
                // 🚩 **取值：同一条 SQL 里接一条 select** ——
                //    按同一套冲突条件把刚写进去的那一行查出来（同一语句 / 同一事务，
                //    看到的就是自己写的值；upsert 已经把行锁住了，并发被串行化）。
                //    ⚠️ source 子查询会被**再渲染一次** ⇒ 它的绑定参数也出现两次，
                //    参数按出现顺序绑定，位置天然对齐。
                int columnCount = ctx.returningColumnCount();
                ctx.sql("; select ");
                ctx.enter(AbstractSqlBuilder.ScopeType.COMMA);
                for (int i = 0; i < columnCount; i++) {
                    if (i > 0) {
                        ctx.separator();
                    }
                    ctx.appendReturningColumn(i);
                }
                ctx.leave();
                ctx.sql(" from ");
                ctx.appendTableName();
                ctx.sql(" ");
                ctx.appendTargetAlias();
                ctx.sql(" join ");
                ctx.appendSourceTable();
                ctx.sql(" on (");
                ctx.enter(AbstractSqlBuilder.ScopeType.AND);
                ctx.appendConflictCondition();
                ctx.leave();
                ctx.sql(")");
            }
        }

        @Override
        public boolean isMultiStatement() {
            // 带 returning 时渲染成「upsert; select」两条语句 ——
            // 取值路径要用 execute() + getMoreResults()，不能 executeQuery()
            return true;
        }

        @Override
        public boolean isTargetAliasEnabled() {
            // MySQL 的 insert … on duplicate key update 不支持目标表别名
            return false;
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
     *
     * <p>🚩 <b>目标表加 {@code WITH (HOLDLOCK)}</b> —— 「并发首次 upsert」时，
     * 两个事务可能都判定「冲突键不存在」⇒ 都走 INSERT 分支 ⇒ 输的一方撞唯一键
     * （SQL Server 报 2601 / 2627）。
     * {@code HOLDLOCK} 等价于 {@code SERIALIZABLE}（微软官方 Table Hints 文档：
     * “HOLDLOCK — Equivalent to SERIALIZABLE”），它对<b>索引范围</b>加锁
     * （含尚不存在的键 ⇒ 范围锁）⇒ 第二个事务在 ON 条件扫描阶段就被阻塞，
     * 第一个事务提交后 MERGE <b>重新评估</b> ON 条件 ⇒ 命中已存在的行 ⇒ 走 MATCHED 分支。
     * 微软官方 MERGE 文档的并发章节也明确写：
     * “specifying the HOLDLOCK will prevent against unique key violations”。</p>
     *
     * <p>⚠️ 语法位置：{@code merge into <target> with (holdlock) as <alias> using ...}
     * —— hint 在目标表名之后、别名之前（{@code merge into <target> as <alias> with (holdlock) using ...}
     * 是语法错误）。</p>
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
                    // 🚩 SERIALIZABLE 语义 —— 防「并发首次 upsert」撞唯一键
                    .sql(" with (holdlock)")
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
                    ctx.appendUpdateAssignments(true, true, null, null);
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
     * <p>🚩 <b>带 returning 时渲染成 PL/SQL 块</b> —— Oracle 的
     * {@code MERGE} <b>没有 {@code RETURNING}</b>（18c / 19c / 21c 都没有，
     * 23ai 才加，而且只能 {@code INTO} 变量、不能返回结果集）。
     * 所以这里把 MERGE 包进 {@code begin ... end;} 块：
     * <ol>
     *     <li>{@code merge into ... ;} —— 库侧原子地完成 upsert</li>
     *     <li>{@code select <cols> into v_r0, v_r1 from ... join <source> on <同一套冲突条件>;}</li>
     *     —— 把刚写进去的那一行再查出来（<b>同一事务内</b> ⇒ 看到的就是自己写的值，
     *     行锁也已经把并发串行化了）</li>
     *     <li>{@code ? := v_r0;} —— 逐个拷到 OUT 绑定参数</li>
     * </ol>
     * <b>整个 upsert + 取值仍然是一条语句</b>（一次往返、库侧原子）。</p>
     *
     * <p>⚠️ 第 2 步把 source 子查询<b>渲染了两次</b> ⇒ 它的绑定参数也出现两次
     * （MERGE 的 USING 一次、SELECT 的 JOIN 一次）—— 参数按出现顺序绑定，
     * 位置天然对齐。</p>
     *
     * <p>🚩 <b>整个块包在「冲突重试」循环里</b> —— 「并发首次 upsert」时，
     * 两个事务可能都判定「冲突键不存在」⇒ 都走 INSERT 分支 ⇒ 输的一方撞唯一键
     * （Oracle 报 ORA-00001）。
     * Oracle <b>没有</b> SQL Server 那种「对尚不存在的键加范围锁」的机制
     * （无 gap lock ⇒ 无 HOLDLOCK 等价物）⇒ 只能<b>捕获冲突后重试</b>。
     * 重试是安全的，因为：
     * <ul>
     *     <li>ORA-00001 是<b>语句级</b>失败（不像 SQL Server 的唯一键冲突会废掉整个事务）
     *     ⇒ 同一个事务里重试即可，事务上下文不丢；</li>
     *     <li>输的一方是在<b>等对方提交之后</b>才拿到 ORA-00001
     *     ⇒ 重试时对方那行已可见 ⇒ MERGE 走 MATCHED 分支 ⇒ 拿到正确的下一个值。</li>
     * </ul>
     * 这与 SQL Server 加 {@code WITH (HOLDLOCK)} 的效果<b>对齐</b>：两库在
     * 「并发首次 upsert」下都变成「两个都成功、不重号」。</p>
     *
     * <p>⚠️ 只对 <b>ORA-00001（sqlcode = -1）</b>重试；其它异常原样抛出
     * （业务约束冲突不能被吞掉）。</p>
     */
    private static class OracleRenderer implements InsertFromSelectRenderer {

        /**
         * 冲突重试次数 —— 「并发首次 upsert」时只有<b>第一轮</b>会冲突
         * （重试时对方已提交 ⇒ 走 MATCHED 分支）⇒ 2 次足够，3 次留作余量。
         */
        private static final int MAX_CONFLICT_RETRIES = 3;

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
            // 🚩 **带 returning 时包成 PL/SQL 块** ——
            //    Oracle 的 MERGE 没有 RETURNING（18c/19c/21c 都没有），
            //    所以把 MERGE 放进 begin...end;，用 PL/SQL 变量中转，再拷到 OUT 绑定参数。
            boolean withReturning = ctx.hasReturning();
            int columnCount = ctx.returningColumnCount();
            if (withReturning) {
                ctx.sql("declare ");
                for (int i = 0; i < columnCount; i++) {
                    ctx.sql("v_r")
                            .sql(String.valueOf(i))
                            .sql(" ")
                            .sql(plsqlVariableType(ctx, i))
                            .sql("; ");
                }
                // 🚩 重试循环用的两个变量
                ctx.sql("v_err number; ")
                        .sql("v_attempts number := ")
                        .sql(String.valueOf(MAX_CONFLICT_RETRIES))
                        .sql("; ");
                ctx.sql("begin ");
                // 🚩 **循环体**：MERGE + 取回值 + OUT 赋值 —— 任一步撞 ORA-00001 就重来
                ctx.sql("for i in 1..v_attempts loop ");
                ctx.sql("begin ");
            }
            renderOracleMerge(ctx);
            if (withReturning) {
                // 🚩 **取回值：MERGE 之后再查一次** ——
                //    Oracle 的 MERGE 没有 RETURNING（18c / 19c / 21c 都没有，23ai 才加），
                //    所以用一条 SELECT ... INTO 把刚写进去的那一行查出来：
                //    · 同一事务内 ⇒ 看到的就是自己写的值
                //    · MERGE 已经把行锁住了 ⇒ 并发被串行化，不会读到别人的号
                //    · JOIN 的 ON 条件与 MERGE 的 ON 条件是同一套（同一个冲突键）
                ctx.sql("; ");
                ctx.sql("select ");
                ctx.enter(AbstractSqlBuilder.ScopeType.COMMA);
                for (int i = 0; i < columnCount; i++) {
                    if (i > 0) {
                        ctx.separator();
                    }
                    ctx.appendReturningColumn(i);
                }
                ctx.leave();
                ctx.sql(" into ");
                ctx.enter(AbstractSqlBuilder.ScopeType.COMMA);
                for (int i = 0; i < columnCount; i++) {
                    if (i > 0) {
                        ctx.separator();
                    }
                    ctx.appendReturningVariableName(i);
                }
                ctx.leave();
                ctx.sql(" from ");
                ctx.appendTableName();
                ctx.sql(" ");
                ctx.appendTargetAlias();
                ctx.sql(" join ");
                ctx.appendSourceTable();
                ctx.sql(" on (");
                ctx.enter(AbstractSqlBuilder.ScopeType.AND);
                ctx.appendConflictCondition();
                ctx.leave();
                ctx.sql("); ");
                for (int i = 0; i < columnCount; i++) {
                    ctx.appendReturningVariableAssignment(i);
                    ctx.sql(" ");
                }
                // 🚩 **成功即退出循环** —— 否则循环会继续跑下一轮 ⇒ MERGE 被重复执行
                //    （current_sequence 会被多加一次 ⇒ 跳号）
                ctx.sql("exit; ");
                // 🚩 **异常处理**：只有 ORA-00001（sqlcode = -1）才重试；其它异常原样抛出
                ctx.sql("exception ");
                ctx.sql("when others then ");
                ctx.sql("v_err := sqlcode; ");
                ctx.sql("if v_err = -1 and i < v_attempts then ");
                ctx.sql("null; ");
                ctx.sql("else ");
                ctx.sql("raise; ");
                ctx.sql("end if; ");
                ctx.sql("end; ");
                ctx.sql("end loop; ");
                ctx.sql("end;");
            } else {
                // 🚩 **不带 returning 时也包成带重试的 PL/SQL 块** ——
                //    否则同一份 upsert 在 Oracle 上会出现「一条路径防住并发首次冲突、
                //    另一条路径没防」的不一致（不带 returning 的那条照样会抛 ORA-00001）。
                //    PL/SQL 块对 `executeUpdate()` 是合法的（Oracle 对匿名块返回 0）。
                //
                //    ⚠️ MERGE 部分由 `renderOracleMerge` 统一渲染 —— 两条路径共用同一段代码，
                //    免得改了一处忘了另一处。
                ctx.sql("declare ");
                ctx.sql("v_err number; ")
                        .sql("v_attempts number := ")
                        .sql(String.valueOf(MAX_CONFLICT_RETRIES))
                        .sql("; ");
                ctx.sql("begin ");
                ctx.sql("for i in 1..v_attempts loop ");
                ctx.sql("begin ");
                renderOracleMerge(ctx);
                ctx.sql("; ");
                ctx.sql("exit; ");
                ctx.sql("exception ");
                ctx.sql("when others then ");
                ctx.sql("v_err := sqlcode; ");
                ctx.sql("if v_err = -1 and i < v_attempts then ");
                ctx.sql("null; ");
                ctx.sql("else ");
                ctx.sql("raise; ");
                ctx.sql("end if; ");
                ctx.sql("end; ");
                ctx.sql("end loop; ");
                ctx.sql("end;");
            }
        }

        /**
         * 渲染 MERGE 语句本体（冲突键 + 更新分支 + 插入分支）。
         *
         * <p>带 returning 与不带 returning 两条路径共用 —— 免得改了一处忘了另一处。</p>
         */
        private static void renderOracleMerge(InsertFromSelectContext ctx) {
            ctx.sql("merge into ")
                    .appendTableName()
                    .sql(" ")
                    .appendTargetAlias()
                    .sql(" using ")
                    .appendSourceTable()
                    .sql(" on (")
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
                    ctx.appendUpdateAssignments(true, true, null, null);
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

        /**
         * The PL/SQL type of the variable that holds the i-th returned value.
         *
         * <p>Oracle 没有 boolean 类型，数值列一律用 {@code number}；
         * 字符串列用 {@code varchar2(4000)}（比源列宽，够放下）。</p>
         */
        private static String plsqlVariableType(InsertFromSelectContext ctx, int index) {
            Class<?> javaType = ctx.returningColumnJavaType(index);
            return javaType == String.class ? "varchar2(4000)" : "number";
        }
    }
}
