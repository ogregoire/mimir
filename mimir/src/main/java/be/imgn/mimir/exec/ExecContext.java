package be.imgn.mimir.exec;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.tx.Snapshot;
import be.imgn.mimir.tx.Transaction;

/** What one execution of a statement runs with: its parameters and its view of the data. */
public final class ExecContext {

    private static final int CHECK_MASK = 0x3FF;

    private final Object[] params;
    private final Snapshot snapshot;
    private int steps;

    /**
     * Creates a context.
     *
     * @param params the statement parameters, in runtime representation
     * @param snapshot the view of the data the statement reads
     */
    public ExecContext(Object[] params, Snapshot snapshot) {
        this.params = params;
        this.snapshot = snapshot;
    }

    /**
     * Returns the statement parameters.
     *
     * @return the values, in runtime representation
     */
    public Object[] params() {
        return params;
    }

    /**
     * Returns the view of the data the statement reads.
     *
     * @return the snapshot
     */
    public Snapshot snapshot() {
        return snapshot;
    }

    /**
     * Returns the transaction the statement belongs to.
     *
     * @return the owner of the snapshot
     */
    public Transaction transaction() {
        return snapshot.owner();
    }

    /**
     * Gives the statement the occasion to stop: called for every row a loop handles, it looks at the statement's watch
     * every so many calls.
     *
     * @throws MimirException with SQLSTATE 57014 if the statement was cancelled or has run for too long
     */
    public void check() {
        if ((++steps & CHECK_MASK) == 0) {
            snapshot.owner().watch().check();
        }
    }

    /**
     * Returns a context with other values in place of the parameters, whose view includes what the current command has
     * written so far.
     */
    ExecContext seeingOwnCommand(Object[] values) {
        return new ExecContext(values, snapshot.includingOwnCommand());
    }
}
