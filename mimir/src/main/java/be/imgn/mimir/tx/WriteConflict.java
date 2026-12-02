package be.imgn.mimir.tx;

/**
 * Signals that a READ COMMITTED statement met a row changed by a transaction that committed after the statement's
 * snapshot was taken. The statement is undone and run again with a new snapshot.
 */
public final class WriteConflict extends RuntimeException {

    private static final long serialVersionUID = 1L;

    WriteConflict() {
        super("concurrent update", null, false, false);
    }
}
