package be.imgn.mimir;

import java.time.Duration;
import java.util.List;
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

    /**
     * Prepares one SQL statement for repeated execution.
     *
     * @param sql the statement, with parameters written {@code $1}, {@code $2}, … or {@code ?}
     * @return the prepared statement, to be closed by the caller
     * @throws MimirException if the statement is not valid SQL
     */
    PreparedQuery prepare(String sql);

    /**
     * Prepares one SQL statement and, if it is an {@code INSERT} without a {@code RETURNING} clause, makes it return
     * columns of the rows it inserts, as that clause would. Other statements are prepared unchanged.
     *
     * @param sql the statement
     * @param returning the names of the columns to return, compared without regard to case; if empty, the identity
     *     columns of the table
     * @return the prepared statement, to be closed by the caller
     * @throws MimirException if the statement is not valid SQL
     */
    PreparedQuery prepare(String sql, List<String> returning);

    /**
     * Asks the statement this session is running to stop. It may be called from any thread; the statement then fails
     * with SQLSTATE 57014, like any failed statement. Nothing happens if no statement is running.
     */
    void cancel();

    /**
     * Returns how long a statement of this session waits for a transaction that holds a row it needs, or for the
     * schema, before it fails with SQLSTATE 55P03.
     *
     * @return the limit, zero for none
     */
    Duration lockTimeout();

    /**
     * Sets how long a statement of this session waits for a lock; it applies to the statements that start after.
     *
     * @param limit the limit, zero for none
     * @throws IllegalArgumentException if the limit is negative
     */
    void lockTimeout(Duration limit);

    /**
     * Returns how long a statement of this session runs, the reading of its result included, before it fails with
     * SQLSTATE 57014.
     *
     * @return the limit, zero for none
     */
    Duration statementTimeout();

    /**
     * Sets how long a statement of this session runs; it applies to the statements that start after.
     *
     * @param limit the limit, zero for none
     * @throws IllegalArgumentException if the limit is negative
     */
    void statementTimeout(Duration limit);

    /** Ends the session. */
    @Override
    void close();
}
