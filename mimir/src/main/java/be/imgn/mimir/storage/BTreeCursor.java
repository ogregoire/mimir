package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;
import org.jspecify.annotations.Nullable;

/**
 * An ascending scan over a {@link BTree}.
 *
 * <p>Like {@link HeapCursor}, it works on a private copy, so it holds no latch between calls. Keys inserted behind the
 * scan position after the copy was taken are not seen. The copy is of one leaf at a time or, when the scan is known to
 * end within the next few entries, of those entries only: a lookup of one key then costs no page copy.
 */
public final class BTreeCursor {

    private static final int LOOKAHEAD = 8;
    private static final int[] NO_ENTRIES = new int[0];

    private final BufferPool pool;
    private final MemorySegment page;
    private final int[] ends;
    private final boolean few;
    private int slotCount;
    private int slot;

    /**
     * Starts a scan in a leaf the caller holds latched.
     *
     * @param from the smallest key to return
     * @param stop the bound of the scan, or null for none: the caller wants no entry that sorts after every key
     *     starting with these bytes
     */
    BTreeCursor(BufferPool pool, MemorySegment leaf, MemorySegment from, @Nullable MemorySegment stop) {
        this.pool = pool;
        int start = Node.position(Node.search(leaf, from));
        int count = Page.slotCount(leaf);
        int end = start;
        boolean bounded = false;
        if (stop != null) {
            int limit = Math.min(count, start + LOOKAHEAD);
            while (end < limit && !Node.past(leaf, Page.offset(leaf, end), Node.keyLength(leaf, end), stop)) {
                end++;
            }
            bounded = end < limit || (end == count && Page.link(leaf) == Page.NO_LINK);
        }
        few = bounded;
        if (bounded) {
            ends = new int[end - start];
            page = entries(leaf, start, ends);
            slotCount = ends.length;
            slot = -1;
        } else {
            ends = NO_ENTRIES;
            page = MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);
            page.copyFrom(leaf);
            slotCount = count;
            slot = start - 1;
        }
    }

    /** Copies some consecutive entries of a leaf one after the other, noting where each ends. */
    private static MemorySegment entries(MemorySegment leaf, int start, int[] ends) {
        int total = 0;
        for (int i = 0; i < ends.length; i++) {
            total += Page.length(leaf, start + i);
            ends[i] = total;
        }
        MemorySegment copy = MemorySegment.ofArray(new byte[total]);
        for (int i = 0; i < ends.length; i++) {
            int length = Page.length(leaf, start + i);
            MemorySegment.copy(leaf, Page.offset(leaf, start + i), copy, ends[i] - length, length);
        }
        return copy;
    }

    /**
     * Moves to the next key.
     *
     * @return {@code false} when the scan is over
     */
    public boolean next() {
        slot++;
        if (few) {
            return slot < slotCount;
        }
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
     * Returns the private copy holding the current key.
     *
     * @return the segment {@link #keyOffset()} refers to, valid until the next call to {@link #next()}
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
        if (few) {
            return slot == 0 ? 0 : ends[slot - 1];
        }
        return Page.offset(page, slot);
    }

    /**
     * Returns the length of the current key.
     *
     * @return the key length in bytes
     */
    public int keyLength() {
        if (few) {
            return ends[slot] - keyOffset() - Node.VALUE_SIZE;
        }
        return Node.keyLength(page, slot);
    }

    /**
     * Returns the value stored with the current key.
     *
     * @return the value
     */
    public long value() {
        if (few) {
            return page.get(Mem.LONG, (long) ends[slot] - Node.VALUE_SIZE);
        }
        return Node.value(page, slot);
    }

    /**
     * Tells whether the current key lies beyond a bound.
     *
     * @param stop the bound
     * @return whether the key sorts after every key that starts with the bytes of the bound
     */
    public boolean past(MemorySegment stop) {
        return Node.past(page, keyOffset(), keyLength(), stop);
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
