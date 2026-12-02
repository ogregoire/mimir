package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.StampedLock;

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

    private final int index;
    private final MemorySegment data;
    private final StampedLock latch = new StampedLock();
    private final AtomicInteger pins = new AtomicInteger();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private volatile long pageId = NO_PAGE;
    private volatile boolean referenced;

    Frame(int index, MemorySegment data) {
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

    /**
     * Acquires the latch in shared mode.
     *
     * @return the stamp to release it with
     */
    public long lockShared() {
        return latch.readLock();
    }

    /**
     * Releases a shared latch.
     *
     * @param stamp the stamp returned by {@link #lockShared()}
     */
    public void unlockShared(long stamp) {
        latch.unlockRead(stamp);
    }

    /**
     * Acquires the latch in exclusive mode.
     *
     * @return the stamp to release it with
     */
    public long lockExclusive() {
        return latch.writeLock();
    }

    /**
     * Releases an exclusive latch.
     *
     * @param stamp the stamp returned by {@link #lockExclusive()}
     */
    public void unlockExclusive(long stamp) {
        latch.unlockWrite(stamp);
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
    void release() {
        pageId = NO_PAGE;
        pins.set(0);
    }
}
