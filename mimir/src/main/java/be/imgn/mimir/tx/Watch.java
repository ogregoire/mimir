package be.imgn.mimir.tx;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.time.Duration;

/**
 * The limits of the statement a session is running: until when it may run, how long it may wait for a transaction that
 * holds a row it needs, and whether someone asked for it to stop.
 *
 * <p>A statement is never stopped by interrupting its thread, which would close the files the thread is using. It looks
 * at its watch instead: between slices of every wait, and every so many rows.
 */
public final class Watch {

    /** The watch of work that nothing limits and nobody can cancel. */
    public static final Watch NONE = new Watch(Duration.ZERO, Duration.ZERO);

    private static final long NEVER = Long.MAX_VALUE;

    private final long deadline;
    private final long lockTimeout;
    private volatile boolean cancelled;

    /**
     * Starts the watch of a statement.
     *
     * @param statementTimeout how long the statement may run from now, zero for no limit
     * @param lockTimeout how long each of its waits for another transaction may last, zero for no limit
     */
    public Watch(Duration statementTimeout, Duration lockTimeout) {
        this.deadline = statementTimeout.isZero() ? NEVER : System.nanoTime() + statementTimeout.toNanos();
        this.lockTimeout = lockTimeout.toNanos();
    }

    /** Asks the statement to stop; it does at its next look at the watch. */
    public void cancel() {
        cancelled = true;
    }

    /**
     * Stops the statement if it was cancelled or has run for too long.
     *
     * @throws MimirException with SQLSTATE 57014 if the statement must stop
     */
    public void check() {
        if (cancelled) {
            throw new MimirException(SqlState.QUERY_CANCELED, "canceling statement due to user request");
        }
        if (deadline != NEVER && System.nanoTime() - deadline >= 0) {
            throw new MimirException(SqlState.QUERY_CANCELED, "canceling statement due to statement timeout");
        }
    }

    /**
     * Returns how long a wait for another transaction may last.
     *
     * @return the limit in nanoseconds, zero for none
     */
    public long lockTimeoutNanos() {
        return lockTimeout;
    }
}
