package be.imgn.mimir;

/** What a statement does, as far as a client needs to know before executing it. */
public enum StatementKind {
    /** A query: it returns rows and changes nothing. */
    QUERY,
    /** {@code INSERT}, {@code UPDATE}, {@code DELETE} or {@code TRUNCATE}: it changes rows. */
    ROWS,
    /** {@code CREATE} or {@code DROP}: it changes the schema and cannot run inside a transaction block. */
    DEFINITION,
    /** {@code VACUUM} or {@code EXPLAIN}. {@code VACUUM} cannot run inside a transaction block. */
    UTILITY,
    /** {@code BEGIN}, {@code COMMIT}, {@code ROLLBACK}, savepoints and {@code SET TRANSACTION}. */
    TRANSACTION
}
