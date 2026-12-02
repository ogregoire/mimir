package be.imgn.mimir;

import org.jspecify.annotations.Nullable;

/**
 * A statement of any kind, parsed once and executed many times with different parameter values.
 *
 * <p>A prepared statement belongs to the {@link Session} that created it and, like it, is not thread-safe.
 */
public interface PreparedQuery extends AutoCloseable {

    /**
     * Returns the number of parameters the statement takes.
     *
     * @return the highest parameter index the statement uses, zero if it has no parameters
     */
    int parameterCount();

    /**
     * Tells what the statement does.
     *
     * @return the kind of the statement
     */
    StatementKind kind();

    /**
     * Executes the statement.
     *
     * @param parameters the parameter values, in order
     * @return the result, to be closed by the caller
     * @throws MimirException if the statement fails, or if it or its session is closed
     */
    Result execute(@Nullable Object... parameters);

    /** Releases the statement. It must not be executed afterwards. */
    @Override
    void close();
}
