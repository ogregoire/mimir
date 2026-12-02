package be.imgn.mimir.type;

/** The families of SQL types Mimir knows. */
public enum TypeKind {
    /** The type of an untyped {@code NULL} or of a parameter not yet inferred. */
    UNKNOWN,
    /** {@code BOOLEAN}. */
    BOOLEAN,
    /** {@code SMALLINT}, 16-bit. */
    SMALLINT,
    /** {@code INTEGER}, 32-bit. */
    INTEGER,
    /** {@code BIGINT}, 64-bit. */
    BIGINT,
    /** {@code REAL}, 32-bit floating point. */
    REAL,
    /** {@code DOUBLE PRECISION}, 64-bit floating point. */
    DOUBLE,
    /** {@code NUMERIC}, arbitrary precision decimal. */
    NUMERIC,
    /** {@code TEXT} and {@code VARCHAR(n)}. */
    TEXT,
    /** {@code BYTEA}. */
    BYTEA,
    /** {@code DATE}. */
    DATE,
    /** {@code TIME}. */
    TIME,
    /** {@code TIMESTAMP}. */
    TIMESTAMP,
    /** {@code TIMESTAMP WITH TIME ZONE}. */
    TIMESTAMPTZ,
    /** {@code UUID}. */
    UUID
}
