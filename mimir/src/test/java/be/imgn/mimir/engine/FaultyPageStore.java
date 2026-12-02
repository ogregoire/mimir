package be.imgn.mimir.engine;

import be.imgn.mimir.storage.PageStore;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A page store that behaves like a disk with a write cache: page writes reach the file underneath only when the store
 * is synced. A simulated crash loses some of the writes not synced yet and tears others.
 */
final class FaultyPageStore implements PageStore {

    private final PageStore inner;
    private final Map<Long, byte[]> unsynced = new ConcurrentHashMap<>();
    private int lost;
    private int torn;

    FaultyPageStore(PageStore inner) {
        this.inner = inner;
    }

    @Override
    public long pageCount() {
        return inner.pageCount();
    }

    @Override
    public long allocate() {
        return inner.allocate();
    }

    @Override
    public void ensure(long pageId) {
        inner.ensure(pageId);
    }

    @Override
    public void read(long pageId, MemorySegment target) {
        byte[] pending = unsynced.get(pageId);
        if (pending != null) {
            target.copyFrom(MemorySegment.ofArray(pending));
        } else {
            inner.read(pageId, target);
        }
    }

    @Override
    public void write(long pageId, MemorySegment source) {
        unsynced.put(pageId, source.toArray(ValueLayout.JAVA_BYTE));
    }

    @Override
    public synchronized void sync() {
        for (Map.Entry<Long, byte[]> write : unsynced.entrySet()) {
            inner.write(write.getKey(), MemorySegment.ofArray(write.getValue()));
        }
        unsynced.clear();
        inner.sync();
    }

    @Override
    public void close() {
        inner.close();
    }

    /** Lets each unsynced write be lost, reach the file whole, or reach it only in part. */
    synchronized void crash(Random random) {
        for (Map.Entry<Long, byte[]> write : unsynced.entrySet()) {
            int fate = random.nextInt(10);
            byte[] page = write.getValue();
            if (fate < 4) {
                lost++;
            } else if (fate < 7) {
                inner.write(write.getKey(), MemorySegment.ofArray(page));
            } else {
                MemorySegment mixed = MemorySegment.ofArray(new byte[PAGE_SIZE]);
                inner.read(write.getKey(), mixed);
                int cut = 1 + random.nextInt(PAGE_SIZE - 1);
                MemorySegment.copy(MemorySegment.ofArray(page), 0, mixed, 0, cut);
                inner.write(write.getKey(), mixed);
                torn++;
            }
        }
        unsynced.clear();
        inner.sync();
    }

    int lost() {
        return lost;
    }

    int torn() {
        return torn;
    }
}
