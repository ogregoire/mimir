package be.imgn.mimir;

/** SQLSTATE codes used by the engine, named as in the PostgreSQL error code table. */
public final class SqlState {

    /** The length of every SQLSTATE code. */
    public static final int LENGTH = 5;

    /** The requested feature is not supported. */
    public static final String FEATURE_NOT_SUPPORTED = "0A000";

    /** A named object such as a type does not exist. */
    public static final String UNDEFINED_OBJECT = "42704";

    /** The statement is not valid SQL. */
    public static final String SYNTAX_ERROR = "42601";

    /** A resource such as the buffer pool is exhausted. */
    public static final String INSUFFICIENT_RESOURCES = "53000";

    /** A value or object exceeds a limit of the implementation. */
    public static final String PROGRAM_LIMIT_EXCEEDED = "54000";

    /** An I/O operation on the underlying storage failed. */
    public static final String IO_ERROR = "58030";

    /** Stored data does not have the expected structure. */
    public static final String DATA_CORRUPTED = "XX001";

    /** An unexpected internal failure. */
    public static final String INTERNAL_ERROR = "XX000";

    private SqlState() {}
}
