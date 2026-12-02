package be.imgn.mimir.storage;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.lang.foreign.MemorySegment;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * An unordered collection of tuples stored in a chain of heap pages.
 *
 * <p>The head page never changes and identifies the file. Its auxiliary pointer remembers the tail of the chain, where
 * inserts go. Tuples are opaque bytes here; their meaning, including versioning, belongs to the layers above.
 */
public final class HeapFile {

    private final BufferPool pool;
    private final long head;
    private final Object extendLock = new Object();
    private final Set<Long> reclaimed = ConcurrentHashMap.newKeySet();
    private volatile long tail;

    private HeapFile(BufferPool pool, long head, long tail) {
        this.pool = pool;
        this.head = head;
        this.tail = tail;
    }

    /**
     * Creates an empty heap file.
     *
     * @param pool the buffer pool to allocate pages from
     * @return the new file
     */
    public static HeapFile create(BufferPool pool) {
        Frame frame = pool.allocate();
        try {
            frame.lockExclusive();
            Page.init(frame.data(), Page.TYPE_HEAP);
            frame.markDirty();
            frame.unlockExclusive();
            return new HeapFile(pool, frame.pageId(), frame.pageId());
        } finally {
            frame.unpin();
        }
    }

    /**
     * Opens an existing heap file.
     *
     * @param pool the buffer pool holding the file's pages
     * @param head the head page, as returned by {@link #headPage()}
     * @return the file
     * @throws MimirException if {@code head} is not a heap page
     */
    public static HeapFile open(BufferPool pool, long head) {
        Frame frame = pool.pin(head);
        try {
            frame.lockShared();
            byte type = Page.type(frame.data());
            long tail = Page.aux(frame.data());
            frame.unlockShared();
            if (type != Page.TYPE_HEAP) {
                throw new MimirException(SqlState.DATA_CORRUPTED, "page " + head + " is not a heap page");
            }
            return new HeapFile(pool, head, lastPage(pool, tail == Page.NO_LINK ? head : tail));
        } finally {
            frame.unpin();
        }
    }

    /**
     * Follows the chain from the recorded tail to its real end: after a crash the record that moved the tail pointer
     * may be missing while the page it would point to is linked already.
     */
    private static long lastPage(BufferPool pool, long from) {
        long page = from;
        while (true) {
            Frame frame = pool.pin(page);
            frame.lockShared();
            long next = Page.link(frame.data());
            frame.unlockShared();
            frame.unpin();
            if (next == Page.NO_LINK) {
                return page;
            }
            page = next;
        }
    }

    /**
     * Returns the page that identifies this file.
     *
     * @return the head page id
     */
    public long headPage() {
        return head;
    }

    /**
     * Stores a tuple.
     *
     * @param tuple the tuple bytes
     * @return the identifier of the stored tuple
     * @throws MimirException if the tuple is larger than a page can hold
     */
    public long insert(MemorySegment tuple) {
        return insert(tuple, null);
    }

    /**
     * Stores a tuple and journals a note with the change.
     *
     * @param tuple the tuple bytes
     * @param note computes, from the identifier the tuple gets, the note to journal with the insertion; or null
     * @return the identifier of the stored tuple
     * @throws MimirException if the tuple is larger than a page can hold
     */
    public long insert(MemorySegment tuple, @Nullable LongFunction<byte[]> note) {
        long size = tuple.byteSize();
        if (size > Page.MAX_ITEM_SIZE) {
            throw new MimirException(
                    SqlState.PROGRAM_LIMIT_EXCEEDED,
                    "row of " + size + " bytes exceeds the maximum of " + Page.MAX_ITEM_SIZE);
        }
        Iterator<Long> pages = reclaimed.iterator();
        while (pages.hasNext()) {
            long tid = tryInsert(pages.next(), tuple, note);
            if (tid >= 0) {
                return tid;
            }
            pages.remove();
        }
        while (true) {
            long target = tail;
            long tid = tryInsert(target, tuple, note);
            if (tid >= 0) {
                return tid;
            }
            extend(target);
        }
    }

    /**
     * Shows a tuple to a visitor under a shared latch.
     *
     * @param tid the tuple identifier
     * @param visitor the reader
     * @return {@code false} if no tuple is stored under {@code tid}
     */
    public boolean read(long tid, TupleVisitor visitor) {
        Frame frame = pool.pin(Tid.page(tid));
        frame.lockShared();
        try {
            return visit(frame.data(), Tid.slot(tid), visitor);
        } finally {
            frame.unlockShared();
            frame.unpin();
        }
    }

    /**
     * Lets a visitor change a tuple in place, without changing its length, under an exclusive latch.
     *
     * @param tid the tuple identifier
     * @param visitor the writer
     * @return {@code false} if no tuple is stored under {@code tid}
     */
    public boolean modify(long tid, TupleVisitor visitor) {
        return modify(tid, visitor, null);
    }

    /**
     * Lets a visitor change a tuple in place, without changing its length, under an exclusive latch, and journals a
     * note with the change.
     *
     * @param tid the tuple identifier
     * @param visitor the writer
     * @param note asked after the visitor ran for the note to journal with the change, which may be null; or null
     * @return {@code false} if no tuple is stored under {@code tid}
     */
    public boolean modify(long tid, TupleVisitor visitor, @Nullable Supplier<byte @Nullable []> note) {
        Frame frame = pool.pin(Tid.page(tid));
        frame.lockExclusive();
        try {
            boolean found = visit(frame.data(), Tid.slot(tid), visitor);
            if (found) {
                frame.markDirty();
                frame.note(note == null ? null : note.get());
            }
            return found;
        } finally {
            frame.unlockExclusive();
            frame.unpin();
        }
    }

    /**
     * Removes a tuple and makes its slot reusable.
     *
     * @param tid the tuple identifier
     */
    public void delete(long tid) {
        delete(tid, null);
    }

    /**
     * Removes a tuple, makes its slot reusable and journals a note with the change.
     *
     * @param tid the tuple identifier
     * @param note the note to journal with the removal, or null
     */
    public void delete(long tid, byte @Nullable [] note) {
        Frame frame = pool.pin(Tid.page(tid));
        frame.lockExclusive();
        try {
            int slot = Tid.slot(tid);
            if (slot < Page.slotCount(frame.data())) {
                Page.free(frame.data(), slot);
                frame.markDirty();
                frame.note(note);
            }
        } finally {
            frame.unlockExclusive();
            frame.unpin();
        }
    }

    /**
     * Notes that tuples of a page were removed, so that later inserts try the page before extending the file. The note
     * is kept in memory only and dropped when the page turns out to be full.
     *
     * @param pageId a page of this file
     */
    public void reclaimed(long pageId) {
        reclaimed.add(pageId);
    }

    /**
     * Starts a scan over every tuple of the file.
     *
     * @return a cursor positioned before the first tuple
     */
    public HeapCursor cursor() {
        return new HeapCursor(pool, head);
    }

    private static boolean visit(MemorySegment page, int slot, TupleVisitor visitor) {
        if (slot >= Page.slotCount(page)) {
            return false;
        }
        int offset = Page.offset(page, slot);
        if (offset == 0) {
            return false;
        }
        visitor.visit(page, offset, Page.length(page, slot));
        return true;
    }

    private long tryInsert(long pageId, MemorySegment tuple, @Nullable LongFunction<byte[]> note) {
        int size = (int) tuple.byteSize();
        Frame frame = pool.pin(pageId);
        frame.lockExclusive();
        try {
            MemorySegment page = frame.data();
            int slot = Page.allocate(page, size);
            if (slot == Page.NO_SPACE) {
                return Page.NO_SPACE;
            }
            MemorySegment.copy(tuple, 0, page, Page.offset(page, slot), size);
            frame.markDirty();
            long tid = Tid.of(pageId, slot);
            frame.note(note == null ? null : note.apply(tid));
            return tid;
        } finally {
            frame.unlockExclusive();
            frame.unpin();
        }
    }

    /** Appends a page after {@code fullTail}, unless another thread already did. */
    private void extend(long fullTail) {
        synchronized (extendLock) {
            if (tail != fullTail) {
                return;
            }
            long newTail = newPage();
            setPointer(fullTail, newTail, false);
            setPointer(head, newTail, true);
            tail = newTail;
        }
    }

    private long newPage() {
        Frame frame = pool.allocate();
        frame.lockExclusive();
        try {
            Page.init(frame.data(), Page.TYPE_HEAP);
            frame.markDirty();
            return frame.pageId();
        } finally {
            frame.unlockExclusive();
            frame.unpin();
        }
    }

    private void setPointer(long pageId, long target, boolean aux) {
        Frame frame = pool.pin(pageId);
        frame.lockExclusive();
        try {
            if (aux) {
                Page.aux(frame.data(), target);
            } else {
                Page.link(frame.data(), target);
            }
            frame.markDirty();
        } finally {
            frame.unlockExclusive();
            frame.unpin();
        }
    }
}
