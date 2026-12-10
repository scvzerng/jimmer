package org.babyfish.jimmer.sql.runtime;

/**
 * The placeholder of an OUT bind parameter that receives a returned value.
 *
 * <p>Oracle's {@code MERGE} has no {@code RETURNING} clause (18c / 19c / 21c
 * don't; 23ai added it but it can only target variables, never a result set),
 * so the statement must be executed as a {@link java.sql.CallableStatement}.
 * This marker tells the executor that the variable at this position is an
 * OUT parameter rather than an input value.</p>
 *
 * <p>🚩 The marker carries the <b>JDBC type</b> of the OUT parameter — the
 * driver has to know it to register the parameter properly (a NUMBER column
 * needs {@link java.sql.Types#NUMERIC}, a VARCHAR2 column needs
 * {@link java.sql.Types#VARCHAR}).</p>
 */
public final class OutReturningPlaceholder {

    private final int jdbcType;

    private OutReturningPlaceholder(int jdbcType) {
        this.jdbcType = jdbcType;
    }

    /**
     * Create a placeholder for an OUT bind parameter whose value comes from a
     * column of the given Java type.
     */
    public static OutReturningPlaceholder of(Class<?> javaType) {
        return new OutReturningPlaceholder(jdbcTypeOf(javaType));
    }

    public int jdbcType() {
        return jdbcType;
    }

    /**
     * Map the Java type of the returning column to the JDBC type of the OUT
     * bind parameter.
     *
     * <p>Oracle has no boolean type ⇒ a boolean column is a NUMBER(1) ⇒
     * {@link java.sql.Types#NUMERIC} as well.</p>
     */
    private static int jdbcTypeOf(Class<?> javaType) {
        if (javaType == String.class) {
            return java.sql.Types.VARCHAR;
        }
        if (javaType == byte[].class) {
            return java.sql.Types.VARBINARY;
        }
        return java.sql.Types.NUMERIC;
    }

    @Override
    public String toString() {
        return "<out>";
    }
}
