package be.imgn.mimir.tx;

import be.imgn.mimir.storage.BTree;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

/** Undoes the addition of an index entry by removing it. */
public final class RemoveEntry implements Undo {

    static final byte KIND = 3;

    private final BTree tree;
    private final byte[] key;

    /**
     * Creates the undo of an index insertion.
     *
     * @param tree the index
     * @param key the key that was added
     */
    public RemoveEntry(BTree tree, byte[] key) {
        this.tree = tree;
        this.key = key.clone();
    }

    /**
     * Encodes the undo of an index insertion without creating it.
     *
     * @param root the root page of the index
     * @param key the key that is added
     * @return the encoded form
     */
    public static byte[] encode(long root, byte[] key) {
        return ByteBuffer.allocate(1 + Long.BYTES + key.length)
                .put(KIND)
                .putLong(root)
                .put(key)
                .array();
    }

    @Override
    public byte[] encode() {
        return encode(tree.rootPage(), key);
    }

    @Override
    public void undo(byte[] compensation) {
        tree.delete(MemorySegment.ofArray(key), compensation);
    }
}
