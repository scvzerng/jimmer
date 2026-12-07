package org.babyfish.jimmer.sql.kt.ast.mutation

import org.babyfish.jimmer.kt.DslScope
import org.babyfish.jimmer.sql.kt.ast.expression.KExpression
import org.babyfish.jimmer.sql.kt.ast.expression.KNonNullExpression
import org.babyfish.jimmer.sql.kt.ast.expression.KPropExpression
import org.babyfish.jimmer.sql.kt.ast.table.KNonNullTableEx
import org.babyfish.jimmer.sql.kt.ast.table.KPropsLike

@DslScope
interface KMutableUpsert<E : Any, B : KPropsLike> {

    val table: KNonNullTableEx<E>

    val sourceTable: B

    fun <T : Any> key(target: KPropExpression<T>, source: KExpression<out T>)

    fun <T : Any> insert(target: KPropExpression<T>, source: KExpression<out T>)

    /**
     * Assign a physical scalar target only on update, preserving its default on insert.
     * The expression can reference both [table] and [sourceTable].
     */
    fun <T : Any> update(target: KPropExpression<T>, expression: KExpression<out T>)

    fun <T : Any> merge(target: KPropExpression<T>, source: KExpression<out T>)

    fun <T : Any> merge(
        target: KPropExpression<T>,
        insertSource: KExpression<out T>,
        updateExpression: KExpression<out T>
    )

    fun updateWhere(vararg predicates: KNonNullExpression<Boolean>?)

    /**
     * 强制走原生语句（一条 SQL），即使客户端的触发器类型不是 `BINLOG_ONLY`。
     *
     * 默认行为：非 `BINLOG_ONLY` 时 jimmer 要求写库语句能给出 old/new 行镜像（发精确的
     * 事务级实体事件），原生 upsert 给不出 ⇒ 退回物化计划（先查询再逐行写，多条 SQL）。
     *
     * 调用方明确知道「这张表不需要事务级实体事件」时用这个开关跳过那条保守规则。
     * ⚠️ 对确实有实体监听器的表使用会让事件不精确。
     */
    fun forceNative()
}

interface KMutableUpsertReturning<E : Any, B : KPropsLike> :
    KMutableUpsert<E, B>,
    KReturningSelectable
