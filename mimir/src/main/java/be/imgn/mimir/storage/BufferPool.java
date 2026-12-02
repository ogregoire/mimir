package be.imgn.mimir.storage;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * A fixed set of off-heap frames caching the pages of a {@link PageStore}.
 *
 * <p>Lookups go through a lock-striped page table; eviction is a clock sweep that gives recently used frames a second
 * chance. A frame being evicted is written back before its mapping is removed, so a page is never readable from the
 * store in a state older than the one last seen in memory.
 */
public final class BufferPool implements AutoCloseable {

    private static final int STRIPE_COUNT = 64;
    private static final int SWEEPS = 3;

    private final PageStore store;
    private final WriteBarrier barrier;
    private final Arena arena = Arena.ofShared();
    private final Frame[] frames;
    private final LongIntMap[] stripes = new LongIntMap[STRIPE_COUNT];
    private final AtomicInteger hand = new AtomicInteger();
    private final AtomicInteger evicting = new AtomicInteger();
    private final ConcurrentLinkedDeque<MemorySegment> buffers = new ConcurrentLinkedDeque<>();
    private volatile @Nullable PageJournal journal;

    /**
     * Creates a pool.
     *
     * @param store the store whose pages are cached
     * @param frameCount the number of pages kept in memory
     * @param barrier the hook run before each page write
     * @throws IllegalArgumentException if {@code frameCount} is not positive
     */
    public BufferPool(PageStore store, int frameCount, WriteBarrier barrier) {
        if (frameCount <= 0) {
            throw new IllegalArgumentException("frameCount must be positive: " + frameCount);
        }
        this.store = store;
        this.barrier = barrier;
        MemorySegment memory = arena.allocate((long) frameCount * PageStore.PAGE_SIZE, PageStore.PAGE_SIZE);
        frames = new Frame[frameCount];
        for (int i = 0; i < frameCount; i++) {
            frames[i] = new Frame(this, i, memory.asSlice((long) i * PageStore.PAGE_SIZE, PageStore.PAGE_SIZE));
        }
        for (int i = 0; i < STRIPE_COUNT; i++) {
            stripes[i] = new LongIntMap();
        }
    }

    /**
     * Sets where page changes are journaled from now on. Without a journal, changes are not recorded.
     *
     * @param target the journal, or null for none
     */
    public void journal(@Nullable PageJournal target) {
        journal = target;
    }

    boolean journaling() {
        return journal != null;
    }

    /** Journals the changes of latched frames as one record and stores its sequence number in their pages. */
    void record(List<Frame> changed, byte @Nullable [] note) {
        PageJournal target = journal;
        if (target == null || changed.isEmpty()) {
            return;
        }
        long lsn = target.log(changed, note);
        for (Frame frame : changed) {
            Page.lsn(frame.data(), lsn);
        }
    }

    MemorySegment takeBuffer() {
        MemorySegment buffer = buffers.pollFirst();
        return buffer != null ? buffer : MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);
    }

    void giveBuffer(MemorySegment buffer) {
        buffers.addFirst(buffer);
    }

    /**
     * Pins a page, reading it from the store if it is not cached.
     *
     * @param pageId the page to pin
     * @return the frame holding the page; the caller must {@link Frame#unpin()} it
     * @throws MimirException if every frame is pinned
     */
    public Frame pin(long pageId) {
        while (true) {
            Frame frame = lookup(pageId);
            if (frame == null) {
                frame = load(pageId, true);
            }
            if (frame != null) {
                return frame;
            }
        }
    }

    /**
     * Pins a page whose content is about to be replaced as a whole: if it is not cached it is not read from the store,
     * where it may be torn or missing, but starts as zeros.
     *
     * @param pageId the page to pin; the store is extended up to it if needed
     * @return the frame holding the page; the caller must {@link Frame#unpin()} it
     * @throws MimirException if every frame is pinned
     */
    public Frame pinForOverwrite(long pageId) {
        store.ensure(pageId);
        while (true) {
            Frame frame = lookup(pageId);
            if (frame == null) {
                frame = load(pageId, false);
            }
            if (frame != null) {
                return frame;
            }
        }
    }

    /**
     * Allocates a new zeroed page in the store and pins it.
     *
     * @return the frame holding the new page; the caller must {@link Frame#unpin()} it
     * @throws MimirException if every frame is pinned
     */
    public Frame allocate() {
        Frame frame = Objects.requireNonNull(load(store.allocate(), false), "a new page cannot be cached already");
        frame.markDirty();
        return frame;
    }

    /** Writes every dirty page to the store and makes the store durable. */
    public void flush() {
        for (Frame frame : frames) {
            if (!frame.isDirty() || !frame.tryPin()) {
                continue;
            }
            try {
                frame.lockShared();
                try {
                    writeIfDirty(frame);
                } finally {
                    frame.unlockShared();
                }
            } finally {
                frame.unpin();
            }
        }
        while (evicting.get() > 0) {
            Thread.onSpinWait();
        }
        store.sync();
    }

    /** Releases the memory of the pool without writing anything, as when the process dies. */
    public void abandon() {
        arena.close();
    }

    /** Flushes the pool and frees its memory. The store stays open. */
    @Override
    public void close() {
        try {
            flush();
        } finally {
            arena.close();
        }
    }

    private @Nullable Frame lookup(long pageId) {
        LongIntMap stripe = stripe(pageId);
        while (true) {
            synchronized (stripe) {
                int index = stripe.get(pageId);
                if (index == LongIntMap.ABSENT) {
                    return null;
                }
                if (frames[index].tryPin()) {
                    return frames[index];
                }
            }
            Thread.onSpinWait();
        }
    }

    /** Brings a page into a free frame; returns null if another thread cached it first. */
    private @Nullable Frame load(long pageId, boolean read) {
        Frame victim;
        evicting.incrementAndGet();
        try {
            victim = claimVictim();
            evict(victim);
        } finally {
            evicting.decrementAndGet();
        }
        Frame result = null;
        try {
            LongIntMap stripe = stripe(pageId);
            synchronized (stripe) {
                if (stripe.get(pageId) == LongIntMap.ABSENT) {
                    if (read) {
                        store.read(pageId, victim.data());
                        requireIntact(pageId, victim.data());
                    } else {
                        victim.data().fill((byte) 0);
                    }
                    stripe.put(pageId, victim.index());
                    victim.publish(pageId);
                    result = victim;
                }
            }
        } finally {
            if (result == null) {
                victim.vacate();
            }
        }
        return result;
    }

    private static void requireIntact(long pageId, MemorySegment page) {
        if (!Page.intact(page)) {
            throw new MimirException(SqlState.DATA_CORRUPTED, "page " + pageId + " is corrupted: wrong checksum");
        }
    }

    private Frame claimVictim() {
        long attempts = (long) frames.length * SWEEPS;
        for (long i = 0; i < attempts; i++) {
            Frame frame = frames[Math.floorMod(hand.getAndIncrement(), frames.length)];
            if (frame.tryClaim()) {
                return frame;
            }
        }
        throw new MimirException(
                SqlState.INSUFFICIENT_RESOURCES, "buffer pool exhausted: all " + frames.length + " frames are pinned");
    }

    /** Writes back and unmaps the page of a claimed frame. */
    private void evict(Frame victim) {
        long oldPageId = victim.pageId();
        if (oldPageId == Frame.NO_PAGE) {
            return;
        }
        boolean written = false;
        try {
            writeIfDirty(victim);
            written = true;
        } finally {
            if (!written) {
                victim.unclaim();
            }
        }
        LongIntMap stripe = stripe(oldPageId);
        synchronized (stripe) {
            stripe.remove(oldPageId);
        }
    }

    private void writeIfDirty(Frame frame) {
        if (!frame.clearDirty()) {
            return;
        }
        boolean written = false;
        try {
            barrier.beforeWrite(frame.data());
            MemorySegment sealed = MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);
            sealed.copyFrom(frame.data());
            Page.seal(sealed);
            store.write(frame.pageId(), sealed);
            written = true;
        } finally {
            if (!written) {
                frame.markDirty();
            }
        }
    }

    private LongIntMap stripe(long pageId) {
        return stripes[(int) (pageId & (STRIPE_COUNT - 1))];
    }
}
