package be.imgn.mimir;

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

    /** Ends the session. */
    @Override
    void close();
}
