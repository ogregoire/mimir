package be.imgn.mimir;

/**
 * An open database.
 *
 * <p>A database is safe for use by many threads; each thread of work uses its own {@link Session}.
 */
public interface Database extends AutoCloseable {

    /**
     * Opens a session.
     *
     * @return a new session, to be closed by the caller
     */
    Session connect();

    /** Flushes and closes the database. Sessions must not be used afterwards. */
    @Override
    void close();
}
