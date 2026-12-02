package be.imgn.mimir.tx;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;

/**
 * A view of the database: which row versions a statement sees.
 *
 * <p>A transaction counts as committed for the snapshot if it had ended when the snapshot was taken. The snapshot's own
 * transaction is special: its versions are seen if an earlier command created them, so that a statement never sees what
 * it writes itself.
 */
public final class Snapshot {

    private final long next;
    private final long[] active;
    private final Transaction owner;
    private final int command;

    Snapshot(long next, long[] active, Transaction owner, int command) {
        this.next = next;
        this.active = active;
        this.owner = owner;
        this.command = command;
    }

    /**
     * Returns the same view for another command of the owning transaction.
     *
     * @param number the command whose statement will use the snapshot
     * @return a snapshot seeing the transaction's own changes made by commands before {@code number}
     */
    public Snapshot at(int number) {
        return new Snapshot(next, active, owner, number);
    }

    /**
     * Returns the same view extended with what the current command has written so far.
     *
     * @return a snapshot that also sees the versions of its own command
     */
    public Snapshot includingOwnCommand() {
        return at(command + 1);
    }

    /**
     * Returns the transaction the snapshot belongs to.
     *
     * @return the owner
     */
    public Transaction owner() {
        return owner;
    }

    /**
     * Returns the command the snapshot was taken for.
     *
     * @return the command number
     */
    public int command() {
        return command;
    }

    /**
     * Tells whether a transaction had committed when the snapshot was taken.
     *
     * @param xid a transaction id other than the owner's
     * @return whether its changes are part of the view
     */
    public boolean committed(long xid) {
        return xid != TupleHeader.NONE && xid < next && Arrays.binarySearch(active, xid) < 0;
    }

    /**
     * Tells whether the snapshot sees a stored row version.
     *
     * @param page the segment holding the tuple
     * @param offset the offset of the tuple, where its header starts
     * @return whether the version is visible
     */
    public boolean sees(MemorySegment page, long offset) {
        long mine = owner.xid();
        long xmin = TupleHeader.xmin(page, offset);
        boolean created = xmin == mine ? TupleHeader.cmin(page, offset) < command : committed(xmin);
        if (!created) {
            return false;
        }
        long xmax = TupleHeader.xmax(page, offset);
        if (xmax == TupleHeader.NONE) {
            return true;
        }
        boolean deleted = xmax == mine ? TupleHeader.cmax(page, offset) < command : committed(xmax);
        return !deleted;
    }

    /** Every transaction below this id had ended when the snapshot was taken. */
    long horizon() {
        return active.length > 0 ? active[0] : next;
    }
}
