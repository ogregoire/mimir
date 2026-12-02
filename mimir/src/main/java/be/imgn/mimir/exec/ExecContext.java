package be.imgn.mimir.exec;

import be.imgn.mimir.tx.Snapshot;
import be.imgn.mimir.tx.Transaction;

/** What one execution of a statement runs with: its parameters and its view of the data. */
public final class ExecContext {

    private final Object[] params;
    private final Snapshot snapshot;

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

    /** Returns the same context with other values in place of the parameters. */
    ExecContext withParams(Object[] values) {
        return new ExecContext(values, snapshot);
    }
}
