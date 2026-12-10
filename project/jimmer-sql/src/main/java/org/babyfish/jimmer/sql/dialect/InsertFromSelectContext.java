package org.babyfish.jimmer.sql.dialect;

import org.babyfish.jimmer.sql.ast.impl.render.AbstractSqlBuilder;
import org.jetbrains.annotations.Nullable;

/**
 * Semantic rendering context for a native insert/upsert-from-select statement.
 *
 * <p>The dialect owns the SQL grammar. This context owns mutation metadata and
 * AST rendering, so dialect implementations do not depend on mutation internals.</p>
 */
public interface InsertFromSelectContext {

    InsertFromSelectMode getMode();

    boolean hasReturning();

    boolean hasUpdateAssignments();

    boolean hasUpdatePredicates();

    /**
     * Whether key-based conflict detection is restricted to active rows by a
     * logical-delete predicate.
     */
    boolean hasConflictPredicate();

    /**
     * Whether every source expression used by the update branch can be
     * represented by the corresponding inserted column.
     */
    boolean isUpdateExpressionAliasingSupported();

    /**
     * Whether the update branch consists only of direct assignments from the
     * inserted values and has no update predicate.
     */
    boolean isSimpleInsertedValueUpdate();

    /**
     * Whether reacting to any unique-constraint conflict is equivalent to
     * reacting to the explicitly selected conflict target.
     */
    boolean isConflictTargetUnambiguous();

    /**
     * Whether the selected conflict target is safe for native conflict
     * detection when one or more of its properties are nullable.
     *
     * <p>This is always {@code true} for a non-null conflict target. For a
     * nullable key it is true only when the model declares nulls to be not
     * distinct and the current dialect supports that conflict semantics.</p>
     */
    boolean isNullableConflictTargetSupported();

    InsertFromSelectContext sql(String sql);

    InsertFromSelectContext enter(AbstractSqlBuilder.ScopeType type);

    InsertFromSelectContext separator();

    InsertFromSelectContext leave();

    InsertFromSelectContext appendTableName();

    InsertFromSelectContext appendTargetAlias();

    InsertFromSelectContext appendInsertColumns();

    InsertFromSelectContext appendConflictColumns();

    /**
     * Append the active-row predicate for a conditional logical-delete key.
     * When {@code targetAlias} is true, the target-table alias is rendered for
     * merge-style SQL; it is omitted in an {@code ON CONFLICT} target predicate.
     */
    InsertFromSelectContext appendConflictPredicate(boolean targetAlias);

    InsertFromSelectContext appendSourceSelect();

    InsertFromSelectContext appendSourceTable();

    InsertFromSelectContext appendConflictCondition();

    InsertFromSelectContext appendInsertValues();

    /**
     * Append update assignments. When {@code insertedValuePrefix} is non-null,
     * source expressions are replaced by the corresponding inserted column,
     * wrapped by the supplied prefix and suffix.
     *
     * <p>The target alias is controlled separately for the assigned column and
     * for the right-hand side, because several dialects forbid qualifying the
     * assigned column while still requiring the target alias on the right-hand
     * side to keep it unambiguous: PostgreSQL rejects a qualified
     * {@code SET} target with {@code SET target columns cannot be qualified
     * with the relation name}, and rejects an unqualified right-hand side with
     * {@code column reference "…" is ambiguous} (the target row and the
     * {@code excluded} pseudo-table both carry that column).</p>
     */
    InsertFromSelectContext appendUpdateAssignments(
            boolean leftTargetAlias,
            boolean rightTargetAlias,
            @Nullable String insertedValuePrefix,
            @Nullable String insertedValueSuffix
    );

    InsertFromSelectContext appendFakeUpdateAssignment(
            boolean leftTargetAlias,
            boolean rightTargetAlias
    );

    InsertFromSelectContext appendUpdatePredicates(
            @Nullable String insertedValuePrefix,
            @Nullable String insertedValueSuffix
    );

    InsertFromSelectContext appendReturning();

    /**
     * Append the returning columns with a prefix (eg. {@code inserted.} for SqlServer's
     * {@code OUTPUT} clause, where the changed row is addressed by the pseudo-table
     * {@code inserted} / {@code deleted}).
     */
    default InsertFromSelectContext appendReturning(String prefix) {
        throw new UnsupportedOperationException(
                "The returning clause with prefix is not supported by \"" +
                        getClass().getName() +
                        "\""
        );
    }

    /**
     * The number of returning columns.
     *
     * <p>Used by dialects that deliver the returned values through OUT bind
     * parameters rather than through a result set.</p>
     */
    default int returningColumnCount() {
        throw new UnsupportedOperationException(
                "The returning column count is not supported by \"" +
                        getClass().getName() +
                        "\""
        );
    }

    /**
     * The Java type of the i-th returning column (eg. {@code Long} / {@code String}).
     *
     * <p>Used by dialects that deliver the returned values through OUT bind
     * parameters (Oracle's PL/SQL block) — the bind type and the PL/SQL
     * variable type have to match the column's own type.</p>
     *
     * @param index the zero-based index of the returning column
     */
    default Class<?> returningColumnJavaType(int index) {
        throw new UnsupportedOperationException(
                "The returning column type is not supported by \"" +
                        getClass().getName() +
                        "\""
        );
    }

    /**
     * Append the i-th returning column, qualified by the target alias
     * (eg. {@code tb_2_."current_sequence"}).
     *
     * @param index the zero-based index of the returning column
     */
    default InsertFromSelectContext appendReturningColumn(int index) {
        throw new UnsupportedOperationException(
                "The returning column is not supported by \"" +
                        getClass().getName() +
                        "\""
        );
    }

    /**
     * Append the name of the variable that holds the i-th returned value
     * (eg. {@code v_r0}).
     *
     * @param index the zero-based index of the returning column
     */
    default InsertFromSelectContext appendReturningVariableName(int index) {
        throw new UnsupportedOperationException(
                "The returning variable name is not supported by \"" +
                        getClass().getName() +
                        "\""
        );
    }

    /**
     * Append the assignment that copies the variable of the i-th returned value
     * to an OUT bind parameter (eg. {@code ? := v_r0}).
     *
     * @param index the zero-based index of the returning column
     */
    default InsertFromSelectContext appendReturningVariableAssignment(int index) {
        throw new UnsupportedOperationException(
                "The returning variable assignment is not supported by \"" +
                        getClass().getName() +
                        "\""
        );
    }
}
