package be.imgn.mimir;

/** SQLSTATE codes used by the engine, named as in the PostgreSQL error code table. */
public final class SqlState {

    /** The length of every SQLSTATE code. */
    public static final int LENGTH = 5;

    /** The requested feature is not supported. */
    public static final String FEATURE_NOT_SUPPORTED = "0A000";

    /** The statement is not valid SQL. */
    public static final String SYNTAX_ERROR = "42601";

    /** An unexpected internal failure. */
    public static final String INTERNAL_ERROR = "XX000";

    private SqlState() {}
}
