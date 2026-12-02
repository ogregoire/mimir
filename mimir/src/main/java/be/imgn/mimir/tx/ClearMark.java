package be.imgn.mimir.tx;

import be.imgn.mimir.storage.HeapFile;
import java.nio.ByteBuffer;

/** Undoes the deletion of a row version by clearing its {@code xmax}. */
public final class ClearMark implements Undo {

    static final byte KIND = 2;

    private final HeapFile heap;
    private final long tid;

    /**
     * Creates the undo of a deletion mark.
     *
     * @param heap the heap of the version
     * @param tid the identifier of the version
     */
    public ClearMark(HeapFile heap, long tid) {
        this.heap = heap;
        this.tid = tid;
    }

    /**
     * Encodes the undo of a deletion mark without creating it.
     *
     * @param head the head page of the heap
     * @param tid the identifier of the version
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
        heap.modify(
                tid,
                (page, offset, length) -> TupleHeader.delete(page, offset, TupleHeader.NONE, 0),
                () -> compensation);
    }
}
