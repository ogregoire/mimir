package be.imgn.mimir.tx;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.storage.HeapFile;
import java.lang.foreign.MemorySegment;

/** Creates, deletes and judges row versions in a heap on behalf of a transaction. */
public final class Versions {

    /** Returned by {@link #pending} when a version depends on no transaction in progress. */
    public static final long SETTLED = -1L;

    private static final int XMIN = 0;
    private static final int XMAX = 1;

    private Versions() {}

    /**
     * Stores a new version created by the current command of a transaction.
     *
     * @param heap the heap of the table
     * @param tuple the tuple, with room for the header in front of the row
     * @param transaction the creating transaction
     * @return the tuple identifier of the version
     */
    public static long insert(HeapFile heap, byte[] tuple, Transaction transaction) {
        MemorySegment segment = MemorySegment.ofArray(tuple);
        long xid = transaction.writeXid();
        TupleHeader.init(segment, xid, transaction.command());
        long head = heap.headPage();
        long tid = heap.insert(segment, stored -> UndoNote.forward(xid, RemoveVersion.encode(head, stored)));
        transaction.log(new RemoveVersion(heap, tid));
        return tid;
    }

    /**
     * Marks a version the snapshot sees as deleted by its transaction, waiting for a transaction in progress that
     * deleted it first.
     *
     * @param heap the heap of the table
     * @param tid the version
     * @param snapshot the snapshot of the deleting statement
     * @return {@code false} if the transaction's current command had already deleted the version
     * @throws MimirException with SQLSTATE 40001 under REPEATABLE READ if another transaction deleted the version, or
     *     40P01 if waiting for one would be a deadlock
     * @throws WriteConflict under READ COMMITTED if another transaction deleted the version
     */
    public static boolean delete(HeapFile heap, long tid, Snapshot snapshot) {
        Transaction transaction = snapshot.owner();
        long mine = transaction.writeXid();
        int command = transaction.command();
        long[] found = new long[1];
        byte[] mark = UndoNote.forward(mine, ClearMark.encode(heap.headPage(), tid));
        long settled = TupleHeader.NONE;
        while (true) {
            boolean exists = heap.modify(
                    tid,
                    (page, offset, length) -> {
                        found[0] = TupleHeader.xmax(page, offset);
                        if (found[0] == TupleHeader.NONE) {
                            TupleHeader.delete(page, offset, mine, command);
                        }
                    },
                    () -> found[0] == TupleHeader.NONE ? mark : null);
            if (!exists) {
                throw new MimirException(SqlState.INTERNAL_ERROR, "a row version in use has disappeared");
            }
            long other = found[0];
            if (other == TupleHeader.NONE) {
                transaction.log(new ClearMark(heap, tid));
                return true;
            }
            if (other == mine) {
                return false;
            }
            if (transaction.inProgress(other)) {
                transaction.awaitEnd(other);
                settled = TupleHeader.NONE;
            } else if (other == settled) {
                throw transaction.conflict();
            } else {
                settled = other;
            }
        }
    }

    /**
     * Tells which transaction in progress, if any, decides whether a version exists for a writer.
     *
     * @param xmin the creating transaction of the version
     * @param xmax the deleting transaction of the version
     * @param transaction the writer
     * @return the id of another transaction in progress that created or deleted the version, else {@link #SETTLED}
     */
    public static long pending(long xmin, long xmax, Transaction transaction) {
        long mine = transaction.xid();
        if (xmin != mine && transaction.inProgress(xmin)) {
            return xmin;
        }
        if (xmax != TupleHeader.NONE && xmax != mine && transaction.inProgress(xmax)) {
            return xmax;
        }
        return SETTLED;
    }

    /**
     * Reads the creating and deleting transactions of a version.
     *
     * @param heap the heap of the table
     * @param tid the version
     * @param into receives {@code xmin} and {@code xmax}
     * @return {@code false} if no version is stored under {@code tid}
     */
    public static boolean header(HeapFile heap, long tid, long[] into) {
        return heap.read(tid, (page, offset, length) -> {
            into[XMIN] = TupleHeader.xmin(page, offset);
            into[XMAX] = TupleHeader.xmax(page, offset);
        });
    }
}
