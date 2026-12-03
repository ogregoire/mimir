package be.imgn.mimir;

/** SQLSTATE codes used by the engine, named as in the PostgreSQL error code table. */
public final class SqlState {

    /** The length of every SQLSTATE code. */
    public static final int LENGTH = 5;

    /** A column list does not fit the query it names the columns of. */
    public static final String INVALID_COLUMN_REFERENCE = "42P10";

    /** A prepared statement does not exist, or no longer. */
    public static final String INVALID_SQL_STATEMENT_NAME = "26000";

    /** A savepoint does not exist. */
    public static final String INVALID_SAVEPOINT_SPECIFICATION = "3B001";

    /** Transactions wait for each other in a cycle; this one was chosen to fail. */
    public static final String DEADLOCK_DETECTED = "40P01";

    /** A result is not positioned on a row, or was closed. */
    public static final String INVALID_CURSOR_STATE = "24000";

    /** The statement cannot run while a transaction is in progress, or after it has begun to work. */
    public static final String ACTIVE_SQL_TRANSACTION = "25001";

    /** The statement needs a transaction block and there is none. */
    public static final String NO_ACTIVE_SQL_TRANSACTION = "25P01";

    /** The transaction has failed; only a rollback is accepted. */
    public static final String IN_FAILED_SQL_TRANSACTION = "25P02";

    /** The database is already open, here or in another process. */
    public static final String OBJECT_IN_USE = "55006";

    /** A lock could not be obtained in time. */
    public static final String LOCK_NOT_AVAILABLE = "55P03";

    /** The statement was interrupted. */
    public static final String QUERY_CANCELED = "57014";

    /** A subquery used as an expression returned more than one row. */
    public static final String CARDINALITY_VIOLATION = "21000";

    /** The requested feature is not supported. */
    public static final String FEATURE_NOT_SUPPORTED = "0A000";

    /** The session or database is closed. */
    public static final String CONNECTION_DOES_NOT_EXIST = "08003";

    /** A string is too long for its column. */
    public static final String STRING_TOO_LONG = "22001";

    /** A number does not fit its type. */
    public static final String NUMERIC_OUT_OF_RANGE = "22003";

    /** A value cannot be converted to the requested type. */
    public static final String INVALID_DATETIME_FORMAT = "22007";

    /** Division by zero. */
    public static final String DIVISION_BY_ZERO = "22012";

    /** A text value is not a valid representation of the requested type. */
    public static final String INVALID_TEXT_REPRESENTATION = "22P02";

    /** A schema does not exist. */
    public static final String INVALID_SCHEMA_NAME = "3F000";

    /** A NOT NULL column received a null. */
    public static final String NOT_NULL_VIOLATION = "23502";

    /** An object with the name exists already. */
    public static final String DUPLICATE_OBJECT = "42710";

    /** A setting was given a value it cannot take. */
    public static final String INVALID_PARAMETER_VALUE = "22023";

    /** A foreign key cannot be declared as given. */
    public static final String INVALID_FOREIGN_KEY = "42830";

    /** An object cannot be dropped because others depend on it. */
    public static final String DEPENDENT_OBJECTS_STILL_EXIST = "2BP01";

    /** A foreign key constraint is violated. */
    public static final String FOREIGN_KEY_VIOLATION = "23503";

    /** A unique or primary key constraint is violated. */
    public static final String UNIQUE_VIOLATION = "23505";

    /** A CHECK constraint is violated. */
    public static final String CHECK_VIOLATION = "23514";

    /** A statement is not allowed in the current transaction state. */
    public static final String INVALID_TRANSACTION_STATE = "25000";

    /** The transaction was rolled back because of a concurrent update. */
    public static final String SERIALIZATION_FAILURE = "40001";

    /** A value has the wrong type for its use. */
    public static final String DATATYPE_MISMATCH = "42804";

    /** A cast between two types does not exist. */
    public static final String CANNOT_COERCE = "42846";

    /** A column reference matches more than one column. */
    public static final String AMBIGUOUS_COLUMN = "42702";

    /** A column does not exist. */
    public static final String UNDEFINED_COLUMN = "42703";

    /** A function or operator does not exist for the given argument types. */
    public static final String UNDEFINED_FUNCTION = "42883";

    /** A table does not exist. */
    public static final String UNDEFINED_TABLE = "42P01";

    /** A parameter was not given a value. */
    public static final String UNDEFINED_PARAMETER = "42P02";

    /** A table or index of that name already exists. */
    public static final String DUPLICATE_TABLE = "42P07";

    /** A column is specified more than once. */
    public static final String DUPLICATE_COLUMN = "42701";

    /** An aggregate or GROUP BY is used incorrectly. */
    public static final String GROUPING_ERROR = "42803";

    /** A table definition is invalid. */
    public static final String INVALID_TABLE_DEFINITION = "42P16";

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
