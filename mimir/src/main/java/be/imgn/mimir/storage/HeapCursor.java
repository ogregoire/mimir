package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;

/**
 * A forward scan over a {@link HeapFile}.
 *
 * <p>The cursor copies one page at a time into a private buffer under a shared latch, then iterates over the copy
 * without holding any latch or pin. A scan therefore sees each page as of the moment it reached it, and never blocks
 * writers for longer than one page copy.
 */
public final class HeapCursor {

    private final BufferPool pool;
    private final MemorySegment page = MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);
    private long nextPage;
    private long pageId = Page.NO_LINK;
    private int slotCount;
    private int slot = -1;

    HeapCursor(BufferPool pool, long head) {
        this.pool = pool;
        this.nextPage = head;
    }

    /**
     * Moves to the next tuple.
     *
     * @return {@code false} when the scan is over
     */
    public boolean next() {
        while (true) {
            slot++;
            while (slot < slotCount) {
                if (Page.offset(page, slot) != 0) {
                    return true;
                }
                slot++;
            }
            if (nextPage == Page.NO_LINK) {
                return false;
            }
            load();
        }
    }

    /**
     * Returns the identifier of the current tuple.
     *
     * @return the tuple identifier
     */
    public long tid() {
        return Tid.of(pageId, slot);
    }

    /**
     * Returns the private copy of the page holding the current tuple.
     *
     * @return the page copy, valid until the next call to {@link #next()}
     */
    public MemorySegment page() {
        return page;
    }

    /**
     * Returns the offset of the current tuple in {@link #page()}.
     *
     * @return the tuple offset
     */
    public int offset() {
        return Page.offset(page, slot);
    }

    /**
     * Returns the length of the current tuple.
     *
     * @return the tuple length in bytes
     */
    public int length() {
        return Page.length(page, slot);
    }

    private void load() {
        Frame frame = pool.pin(nextPage);
        long stamp = frame.lockShared();
        try {
            page.copyFrom(frame.data());
        } finally {
            frame.unlockShared(stamp);
            frame.unpin();
        }
        pageId = nextPage;
        nextPage = Page.link(page);
        slotCount = Page.slotCount(page);
        slot = -1;
    }
}
