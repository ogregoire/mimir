package be.imgn.mimir;

import org.jspecify.annotations.Nullable;

/**
 * A conversation with a database: the unit that executes statements.
 *
 * <p>This interface is all a client needs, so the same client code can later drive a remote database. A session is not
 * thread-safe.
 */
public interface Session extends AutoCloseable {

    /**
     * Executes one SQL statement.
     *
     * @param sql the statement, with parameters written {@code $1}, {@code $2}, … or {@code ?}
     * @param parameters the parameter values, in order
     * @return the result, to be closed by the caller
     * @throws MimirException if the statement is invalid or fails
     */
    Result execute(String sql, @Nullable Object... parameters);

    /** Ends the session. */
    @Override
    void close();
}
