package be.imgn.mimir.engine;

import be.imgn.mimir.Durability;
import be.imgn.mimir.tx.TxLog;
import be.imgn.mimir.wal.Wal;
import java.nio.ByteBuffer;

/**
 * The log records about transactions: {@link #COMMIT} and {@link #ABORT}, each a type byte followed by the transaction
 * id.
 */
final class LogRecords implements TxLog {

    /** The type of the record of a commit. */
    static final byte COMMIT = 2;

    /** The type of the record that ends a rollback. */
    static final byte ABORT = 3;

    /** The type of the record that completes a checkpoint. */
    static final byte CHECKPOINT = 4;

    private final Wal wal;
    private final Durability durability;

    LogRecords(Wal wal, Durability durability) {
        this.wal = wal;
        this.durability = durability;
    }

    @Override
    public void committed(long xid) {
        long end = wal.append(record(COMMIT, xid));
        if (durability == Durability.SYNC) {
            wal.force(end);
        } else if (durability == Durability.RELAXED) {
            wal.write(end);
        }
    }

    @Override
    public void aborted(long xid) {
        wal.append(record(ABORT, xid));
    }

    @Override
    public long position() {
        return wal.end();
    }

    /**
     * Builds the record of a checkpoint.
     *
     * @param redo the position from which page changes must be replayed
     * @param analysis the position from which the records of transactions must be read
     */
    static byte[] checkpoint(long redo, long analysis) {
        return ByteBuffer.allocate(1 + 2 * Long.BYTES)
                .put(CHECKPOINT)
                .putLong(redo)
                .putLong(analysis)
                .array();
    }

    /** Builds the record that ends a transaction. */
    static byte[] record(byte type, long xid) {
        return ByteBuffer.allocate(1 + Long.BYTES).put(type).putLong(xid).array();
    }
}
