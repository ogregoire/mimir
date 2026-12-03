package be.imgn.mimir.jdbc;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLSyntaxErrorException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransactionRollbackException;
import java.util.Map;
import java.util.function.BiFunction;

/** Turns engine failures into the JDBC exception their SQLSTATE class calls for. */
final class Errors {

    private static final int CLASS_LENGTH = 2;
    private static final Map<String, BiFunction<String, String, SQLException>> BY_CLASS = Map.of(
            "08", SQLNonTransientConnectionException::new,
            "0A", SQLFeatureNotSupportedException::new,
            "22", SQLDataException::new,
            "23", SQLIntegrityConstraintViolationException::new,
            "40", SQLTransactionRollbackException::new,
            "42", SQLSyntaxErrorException::new);

    private static final String CANCEL_REQUEST = "user request";

    private Errors() {}

    /** Converts an engine failure, keeping its message and SQLSTATE and attaching it as the cause. */
    static SQLException translate(MimirException e) {
        String state = e.sqlState();
        boolean timedOut = SqlState.QUERY_CANCELED.equals(state)
                && !String.valueOf(e.getMessage()).endsWith(CANCEL_REQUEST);
        BiFunction<String, String, SQLException> factory = timedOut
                ? SQLTimeoutException::new
                : BY_CLASS.getOrDefault(state.substring(0, CLASS_LENGTH), SQLException::new);
        SQLException translated = factory.apply(e.getMessage(), state);
        translated.initCause(e);
        return translated;
    }

    /** The failure of a method this driver does not implement. */
    static SQLFeatureNotSupportedException unsupported(String what) {
        return new SQLFeatureNotSupportedException(what + " is not supported", SqlState.FEATURE_NOT_SUPPORTED);
    }

    /** The failure of using an object after it was closed. */
    static SQLException closed(String what) {
        return new SQLNonTransientConnectionException("the " + what + " is closed", SqlState.CONNECTION_DOES_NOT_EXIST);
    }

    /** The failure of a value that cannot be read or passed as the type that was asked for. */
    static SQLException conversion(Object value, String target) {
        return new SQLDataException(
                "cannot convert " + value.getClass().getSimpleName() + " '" + value + "' to " + target,
                SqlState.INVALID_TEXT_REPRESENTATION);
    }

    /** The failure of a number that does not fit the type that was asked for. */
    static SQLException outOfRange(Object value, String target) {
        return new SQLDataException("value " + value + " is out of range for " + target, SqlState.NUMERIC_OUT_OF_RANGE);
    }
}
