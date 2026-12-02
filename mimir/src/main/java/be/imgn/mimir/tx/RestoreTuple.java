package be.imgn.mimir.tx;

import be.imgn.mimir.storage.HeapFile;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

/** Undoes the removal of a heap tuple by storing it again, under whatever identifier it then gets. */
public final class RestoreTuple implements Undo {

    static final byte KIND = 4;

    private final HeapFile heap;
    private final byte[] tuple;

    /**
     * Creates the undo of a removal.
     *
     * @param heap the heap the tuple was removed from
     * @param tuple the bytes of the tuple
     */
    public RestoreTuple(HeapFile heap, byte[] tuple) {
        this.heap = heap;
        this.tuple = tuple.clone();
    }

    /**
     * Encodes the undo of a removal without creating it.
     *
     * @param head the head page of the heap
     * @param tuple the bytes of the tuple
     * @return the encoded form
     */
    public static byte[] encode(long head, byte[] tuple) {
        return ByteBuffer.allocate(1 + Long.BYTES + tuple.length)
                .put(KIND)
                .putLong(head)
                .put(tuple)
                .array();
    }

    @Override
    public byte[] encode() {
        return encode(heap.headPage(), tuple);
    }

    @Override
    public void undo(byte[] compensation) {
        restore(compensation);
    }

    /**
     * Stores the tuple again.
     *
     * @param compensation the note to journal with the insertion
     * @return the identifier the tuple now has
     */
    public long restore(byte[] compensation) {
        return heap.insert(MemorySegment.ofArray(tuple), tid -> compensation);
    }
}
