package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;

/**
 * An ascending scan over a {@link BTree}.
 *
 * <p>Like {@link HeapCursor}, it works on a private copy of one leaf at a time, so it holds no latch between calls.
 * Keys inserted behind the scan position after a leaf was copied are not seen.
 */
public final class BTreeCursor {

    private final BufferPool pool;
    private final MemorySegment page = MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);
    private int slotCount;
    private int slot;

    BTreeCursor(BufferPool pool, MemorySegment leaf, MemorySegment from) {
        this.pool = pool;
        page.copyFrom(leaf);
        slotCount = Page.slotCount(page);
        slot = Node.position(Node.search(page, from)) - 1;
    }

    /**
     * Moves to the next key.
     *
     * @return {@code false} when the scan is over
     */
    public boolean next() {
        slot++;
        while (slot >= slotCount) {
            long next = Page.link(page);
            if (next == Page.NO_LINK) {
                return false;
            }
            load(next);
        }
        return true;
    }

    /**
     * Returns the private copy of the leaf holding the current key.
     *
     * @return the page copy, valid until the next call to {@link #next()}
     */
    public MemorySegment page() {
        return page;
    }

    /**
     * Returns the offset of the current key in {@link #page()}.
     *
     * @return the key offset
     */
    public int keyOffset() {
        return Page.offset(page, slot);
    }

    /**
     * Returns the length of the current key.
     *
     * @return the key length in bytes
     */
    public int keyLength() {
        return Node.keyLength(page, slot);
    }

    /**
     * Returns the value of the current key.
     *
     * @return the value
     */
    public long value() {
        return Node.value(page, slot);
    }

    private void load(long pageId) {
        Frame frame = pool.pin(pageId);
        frame.lockShared();
        try {
            page.copyFrom(frame.data());
        } finally {
            frame.unlockShared();
            frame.unpin();
        }
        slotCount = Page.slotCount(page);
        slot = 0;
    }
}
