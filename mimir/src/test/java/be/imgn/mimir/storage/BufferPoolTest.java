package be.imgn.mimir.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.MimirException;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BufferPoolTest {

    @TempDir
    Path dir;

    @Test
    void pagesSurviveEvictionAndReopen() {
        Path file = dir.resolve("data");
        try (FilePageStore store = FilePageStore.open(file);
                BufferPool pool = new BufferPool(store, 4, WriteBarrier.NONE)) {
            for (int i = 0; i < 50; i++) {
                Frame frame = pool.allocate();
                assertThat(frame.pageId()).isEqualTo(i);
                frame.data().set(ValueLayout.JAVA_LONG, 0, i * 31L);
                frame.markDirty();
                frame.unpin();
            }
            for (int i = 0; i < 50; i++) {
                assertThat(read(pool, i)).isEqualTo(i * 31L);
            }
        }
        try (FilePageStore store = FilePageStore.open(file);
                BufferPool pool = new BufferPool(store, 4, WriteBarrier.NONE)) {
            assertThat(store.pageCount()).isEqualTo(50);
            for (int i = 49; i >= 0; i--) {
                assertThat(read(pool, i)).isEqualTo(i * 31L);
            }
        }
    }

    @Test
    void samePageSharesOneFrame() {
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 2, WriteBarrier.NONE)) {
            Frame first = pool.allocate();
            Frame second = pool.pin(first.pageId());
            assertThat(second).isSameAs(first);
            first.unpin();
            second.unpin();
        }
    }

    @Test
    void failsWhenEveryFrameIsPinned() {
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 2, WriteBarrier.NONE)) {
            Frame a = pool.allocate();
            Frame b = pool.allocate();
            assertThatThrownBy(pool::allocate)
                    .isInstanceOf(MimirException.class)
                    .hasFieldOrPropertyWithValue("sqlState", "53000");
            a.unpin();
            Frame c = pool.allocate();
            assertThat(c.pageId()).isEqualTo(3);
            b.unpin();
            c.unpin();
        }
    }

    @Test
    void barrierRunsBeforeEachWrite() {
        List<Long> seen = new ArrayList<>();
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 2, page -> seen.add(page.get(ValueLayout.JAVA_LONG, 0)))) {
            Frame frame = pool.allocate();
            frame.data().set(ValueLayout.JAVA_LONG, 0, 99L);
            frame.unpin();
            pool.flush();
            pool.flush();
        }
        assertThat(seen).containsExactly(99L);
    }

    @Test
    void concurrentUpdatesAreNotLost() throws Exception {
        int pages = 32;
        int threads = 8;
        int rounds = 5_000;
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, threads + 2, WriteBarrier.NONE)) {
            for (int i = 0; i < pages; i++) {
                pool.allocate().unpin();
            }
            try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
                List<Future<?>> futures = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    int seed = t;
                    futures.add(executor.submit(() -> increment(pool, new Random(seed), pages, rounds)));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            }
            long total = 0;
            for (int i = 0; i < pages; i++) {
                total += read(pool, i);
            }
            assertThat(total).isEqualTo((long) threads * rounds);
        }
    }

    private static void increment(BufferPool pool, Random random, int pages, int rounds) {
        for (int i = 0; i < rounds; i++) {
            Frame frame = pool.pin(random.nextInt(pages));
            long stamp = frame.lockExclusive();
            try {
                frame.data().set(ValueLayout.JAVA_LONG, 0, frame.data().get(ValueLayout.JAVA_LONG, 0) + 1);
                frame.markDirty();
            } finally {
                frame.unlockExclusive(stamp);
                frame.unpin();
            }
        }
    }

    private static long read(BufferPool pool, long pageId) {
        Frame frame = pool.pin(pageId);
        try {
            return frame.data().get(ValueLayout.JAVA_LONG, 0);
        } finally {
            frame.unpin();
        }
    }
}
