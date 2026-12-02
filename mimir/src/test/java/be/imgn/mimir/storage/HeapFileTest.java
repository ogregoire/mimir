package be.imgn.mimir.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.MimirException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HeapFileTest {

    @TempDir
    Path dir;

    @Test
    void tuplesSurviveReopen() {
        Path file = dir.resolve("data");
        Map<Long, String> expected = new HashMap<>();
        long head;
        try (FilePageStore store = FilePageStore.open(file);
                BufferPool pool = new BufferPool(store, 8, WriteBarrier.NONE)) {
            HeapFile heap = HeapFile.create(pool);
            head = heap.headPage();
            for (int i = 0; i < 5_000; i++) {
                String value = "row-" + i + "-" + "p".repeat(i % 97);
                expected.put(heap.insert(segment(value)), value);
            }
            assertThat(store.pageCount()).isGreaterThan(10);
        }
        try (FilePageStore store = FilePageStore.open(file);
                BufferPool pool = new BufferPool(store, 8, WriteBarrier.NONE)) {
            HeapFile heap = HeapFile.open(pool, head);
            assertThat(scan(heap)).isEqualTo(expected);
            expected.forEach((tid, value) -> assertThat(read(heap, tid)).isEqualTo(value));
            long pagesBefore = store.pageCount();
            heap.insert(segment("after reopen"));
            assertThat(store.pageCount()).isEqualTo(pagesBefore);
        }
    }

    @Test
    void deleteFreesTheSlotAndModifyChangesInPlace() {
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 8, WriteBarrier.NONE)) {
            HeapFile heap = HeapFile.create(pool);
            long a = heap.insert(segment("aaaa"));
            long b = heap.insert(segment("bbbb"));

            heap.delete(a);
            assertThat(heap.read(a, (page, offset, length) -> {})).isFalse();
            assertThat(heap.modify(a, (page, offset, length) -> {})).isFalse();
            assertThat(heap.modify(b, (page, offset, length) -> page.set(ValueLayout.JAVA_BYTE, offset, (byte) 'B')))
                    .isTrue();

            assertThat(scan(heap)).containsExactly(Map.entry(b, "Bbbb"));
            assertThat(heap.insert(segment("cccc"))).isEqualTo(a);
            assertThat(heap.read(Tid.of(0, 999), (page, offset, length) -> {})).isFalse();
        }
    }

    @Test
    void rejectsOversizedTuples() {
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 8, WriteBarrier.NONE)) {
            HeapFile heap = HeapFile.create(pool);
            MemorySegment huge = MemorySegment.ofArray(new byte[Page.MAX_ITEM_SIZE + 1]);
            assertThatThrownBy(() -> heap.insert(huge))
                    .isInstanceOf(MimirException.class)
                    .hasFieldOrPropertyWithValue("sqlState", "54000");
            assertThat(heap.insert(MemorySegment.ofArray(new byte[Page.MAX_ITEM_SIZE])))
                    .isNotNegative();
        }
    }

    @Test
    void concurrentInsertsAreAllStored() throws Exception {
        int threads = 8;
        int perThread = 3_000;
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 32, WriteBarrier.NONE)) {
            HeapFile heap = HeapFile.create(pool);
            Map<Long, String> expected = new ConcurrentHashMap<>();
            try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
                List<Future<?>> futures = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    int thread = t;
                    futures.add(executor.submit(() -> {
                        for (int i = 0; i < perThread; i++) {
                            String value = "t" + thread + "-" + i;
                            assertThat(expected.put(heap.insert(segment(value)), value))
                                    .isNull();
                        }
                    }));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            }
            assertThat(expected).hasSize(threads * perThread);
            assertThat(scan(heap)).isEqualTo(expected);
        }
    }

    private static MemorySegment segment(String value) {
        return MemorySegment.ofArray(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(HeapFile heap, long tid) {
        String[] result = new String[1];
        heap.read(tid, (page, offset, length) -> result[0] = string(page, offset, length));
        return result[0];
    }

    private static Map<Long, String> scan(HeapFile heap) {
        Map<Long, String> result = new HashMap<>();
        HeapCursor cursor = heap.cursor();
        while (cursor.next()) {
            result.put(cursor.tid(), string(cursor.page(), cursor.offset(), cursor.length()));
        }
        return result;
    }

    private static String string(MemorySegment page, int offset, int length) {
        return new String(page.asSlice(offset, length).toArray(ValueLayout.JAVA_BYTE), StandardCharsets.UTF_8);
    }
}
