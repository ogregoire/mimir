package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.StampedLock;
import org.jspecify.annotations.Nullable;

/**
 * A slot of the buffer pool holding one page in memory.
 *
 * <p>A frame obtained from {@link BufferPool#pin(long)} stays bound to its page until {@link #unpin()}. Pinning does
 * not protect the content: readers and writers additionally take the frame's latch, shared or exclusive, for as long as
 * they look at or change the bytes.
 */
public final class Frame {

    static final long NO_PAGE = -1L;

    private static final int EVICTING = -1;

    private final BufferPool pool;
    private final int index;
    private final MemorySegment data;
    private final StampedLock latch = new StampedLock();
    private final AtomicInteger pins = new AtomicInteger();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private volatile long pageId = NO_PAGE;
    private volatile boolean referenced;
    private @Nullable MemorySegment before;
    private byte @Nullable [] note;
    private boolean modified;

    Frame(BufferPool pool, int index, MemorySegment data) {
        this.pool = pool;
        this.index = index;
        this.data = data;
    }

    /**
     * Returns the page content. Access it only while holding the latch.
     *
     * @return a segment of exactly one page
     */
    public MemorySegment data() {
        return data;
    }

    /**
     * Returns the id of the page held by this frame.
     *
     * @return the page id
     */
    public long pageId() {
        return pageId;
    }

    /** Acquires the latch in shared mode. */
    public void lockShared() {
        latch.asReadLock().lock();
    }

    /** Releases a shared latch held by the caller. */
    public void unlockShared() {
        latch.tryUnlockRead();
    }

    /** Acquires the latch in exclusive mode. */
    public void lockExclusive() {
        latch.asWriteLock().lock();
        modified = false;
        if (pool.journaling()) {
            keepBefore();
        }
    }

    /** Releases the exclusive latch held by the caller. */
    public void unlockExclusive() {
        try {
            if (modified) {
                pool.record(List.of(this), note);
            }
        } finally {
            release();
        }
    }

    /**
     * Returns the content the page had when the exclusive latch was taken.
     *
     * @return the before-image; only while the frame is latched exclusively and changes are journaled
     */
    public MemorySegment before() {
        return Objects.requireNonNull(before, "no before-image is kept for this frame");
    }

    /**
     * Attaches opaque information to the change being made under the exclusive latch; it is journaled with it.
     *
     * @param information the note, or null for none
     */
    public void note(byte @Nullable [] information) {
        note = information;
    }

    /** Copies the page aside so that the change about to be made can be journaled or taken back. */
    void keepBefore() {
        if (before == null) {
            MemorySegment copy = pool.takeBuffer();
            copy.copyFrom(data);
            before = copy;
        }
    }

    boolean isModified() {
        return modified;
    }

    /** Gives the page back the content it had when the exclusive latch was taken. */
    void restore() {
        MemorySegment copy = before;
        if (copy != null && modified) {
            data.copyFrom(copy);
            modified = false;
        }
    }

    /** Releases the exclusive latch without journaling. */
    void release() {
        MemorySegment copy = before;
        before = null;
        note = null;
        modified = false;
        if (copy != null) {
            pool.giveBuffer(copy);
        }
        latch.tryUnlockWrite();
    }

    /**
     * Starts an optimistic read.
     *
     * @return a stamp to pass to {@link #validate(long)}, or zero if the latch is held exclusively
     */
    public long tryOptimisticRead() {
        return latch.tryOptimisticRead();
    }

    /**
     * Tells whether no writer held the latch since the optimistic read started.
     *
     * @param stamp the stamp returned by {@link #tryOptimisticRead()}
     * @return {@code true} if what was read is consistent
     */
    public boolean validate(long stamp) {
        return latch.validate(stamp);
    }

    /** Records that the content was changed and must be written back before eviction. */
    public void markDirty() {
        dirty.set(true);
        modified = true;
    }

    /** Releases one pin. The frame must not be used afterwards. */
    public void unpin() {
        referenced = true;
        pins.decrementAndGet();
    }

    int index() {
        return index;
    }

    boolean isDirty() {
        return dirty.get();
    }

    boolean clearDirty() {
        return dirty.getAndSet(false);
    }

    boolean tryPin() {
        while (true) {
            int current = pins.get();
            if (current < 0) {
                return false;
            }
            if (pins.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    /** Claims an unpinned, not recently used frame for eviction, giving a second chance otherwise. */
    boolean tryClaim() {
        if (pins.get() != 0) {
            return false;
        }
        if (referenced) {
            referenced = false;
            return false;
        }
        return pins.compareAndSet(0, EVICTING);
    }

    /** Binds a claimed frame to a page and hands it out with one pin. */
    void publish(long newPageId) {
        pageId = newPageId;
        dirty.set(false);
        referenced = true;
        pins.set(1);
    }

    /** Gives up a claim, leaving the frame bound to whatever page it held. */
    void unclaim() {
        pins.set(0);
    }

    /** Gives up a claim on a frame whose page was evicted. */
    void vacate() {
        pageId = NO_PAGE;
        pins.set(0);
    }
}
