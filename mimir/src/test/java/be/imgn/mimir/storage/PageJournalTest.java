package be.imgn.mimir.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PageJournalTest {

    private static final int UNLOGGED = 12;

    @TempDir
    Path dir;

    private static MemorySegment key(int value) {
        return MemorySegment.ofArray(String.format("key-%08d", value).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void everyChangeOfAPageIsJournaledUnderItsLatch() {
        Shadow shadow = new Shadow();
        Random random = new Random(42);
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 24, WriteBarrier.NONE)) {
            pool.journal(shadow);
            BTree tree = BTree.create(pool);
            HeapFile heap = HeapFile.create(pool);
            List<Long> tids = new ArrayList<>();
            for (int i = 0; i < 30_000; i++) {
                int k = random.nextInt(20_000);
                if (random.nextInt(4) == 0) {
                    tree.delete(key(k));
                } else {
                    tree.insert(key(k), k);
                }
                if (random.nextInt(3) == 0 && !tids.isEmpty()) {
                    long tid = tids.remove(random.nextInt(tids.size()));
                    if (random.nextBoolean()) {
                        heap.delete(tid);
                    } else {
                        heap.modify(tid, (page, offset, length) -> page.set(Mem.INT, offset, 7));
                        tids.add(tid);
                    }
                } else {
                    tids.add(heap.insert(MemorySegment.ofArray(new byte[20 + random.nextInt(200)])));
                }
            }
            pool.flush();
            assertThat(shadow.groupSizes).contains(1, 3);
            assertThat(shadow.notes).isZero();
            MemorySegment page = MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);
            for (Map.Entry<Long, byte[]> entry : shadow.pages.entrySet()) {
                store.read(entry.getKey(), page);
                assertThat(Shadow.body(page))
                        .as("page %d on disk", entry.getKey())
                        .isEqualTo(Shadow.body(entry.getValue()));
                assertThat(Page.lsn(page)).isPositive();
            }
            assertThat(shadow.pages).hasSize((int) store.pageCount());
        }
    }

    /** A journal that keeps the last journaled content of every page and checks that nothing changed in between. */
    private static final class Shadow implements PageJournal {
        private final Map<Long, byte[]> pages = new HashMap<>();
        private final AtomicLong lsn = new AtomicLong();
        private final List<Integer> groupSizes = new ArrayList<>();
        private int notes;

        @Override
        public synchronized long log(List<Frame> frames, byte @Nullable [] note) {
            for (Frame frame : frames) {
                byte[] known = pages.computeIfAbsent(frame.pageId(), id -> new byte[PageStore.PAGE_SIZE]);
                assertThat(body(frame.before()))
                        .as("page %d before", frame.pageId())
                        .isEqualTo(body(known));
                pages.put(frame.pageId(), frame.data().toArray(ValueLayout.JAVA_BYTE));
            }
            groupSizes.add(frames.size());
            notes += note == null ? 0 : 1;
            return lsn.incrementAndGet();
        }

        private static byte[] body(MemorySegment page) {
            return page.asSlice(UNLOGGED).toArray(ValueLayout.JAVA_BYTE);
        }

        private static byte[] body(byte[] page) {
            return body(MemorySegment.ofArray(page));
        }
    }
}
