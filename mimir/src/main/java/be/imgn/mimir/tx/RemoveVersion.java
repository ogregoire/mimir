package be.imgn.mimir.tx;

import be.imgn.mimir.storage.HeapFile;
import java.nio.ByteBuffer;

/** Undoes the creation of a row version, or of any heap tuple, by removing it. */
public final class RemoveVersion implements Undo {

    static final byte KIND = 1;

    private final HeapFile heap;
    private final long tid;

    /**
     * Creates the undo of an insertion.
     *
     * @param heap the heap the tuple was stored in
     * @param tid the identifier it got
     */
    public RemoveVersion(HeapFile heap, long tid) {
        this.heap = heap;
        this.tid = tid;
    }

    /**
     * Encodes the undo of an insertion without creating it.
     *
     * @param head the head page of the heap
     * @param tid the identifier of the tuple
     * @return the encoded form
     */
    public static byte[] encode(long head, long tid) {
        return ByteBuffer.allocate(1 + 2 * Long.BYTES)
                .put(KIND)
                .putLong(head)
                .putLong(tid)
                .array();
    }

    @Override
    public byte[] encode() {
        return encode(heap.headPage(), tid);
    }

    @Override
    public void undo(byte[] compensation) {
        heap.delete(tid, compensation);
    }
}
