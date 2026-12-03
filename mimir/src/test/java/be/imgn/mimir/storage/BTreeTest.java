package be.imgn.mimir.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.MimirException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BTreeTest {

    @TempDir
    Path dir;

    @Test
    void matchesTreeMapUnderRandomOperationsAndSurvivesReopen() {
        Path file = dir.resolve("data");
        TreeMap<String, Long> model = new TreeMap<>();
        Random random = new Random(1);
        long root;
        try (FilePageStore store = FilePageStore.open(file);
                BufferPool pool = new BufferPool(store, 64, WriteBarrier.NONE)) {
            BTree tree = BTree.create(pool);
            root = tree.rootPage();
            for (int i = 0; i < 120_000; i++) {
                String key = "k" + random.nextInt(60_000) + "/" + "x".repeat(random.nextInt(180));
                if (random.nextInt(4) == 0) {
                    assertThat(tree.delete(key(key))).isEqualTo(model.remove(key) != null);
                } else {
                    assertThat(tree.insert(key(key), i)).isEqualTo(model.putIfAbsent(key, (long) i) == null);
                }
            }
            assertThat(store.pageCount()).isGreaterThan(500);
            assertThat(scan(tree, null)).isEqualTo(new ArrayList<>(model.entrySet()));
        }
        try (FilePageStore store = FilePageStore.open(file);
                BufferPool pool = new BufferPool(store, 64, WriteBarrier.NONE)) {
            BTree tree = BTree.open(pool, root);
            model.forEach((key, value) -> assertThat(tree.get(key(key))).isEqualTo(value));
            assertThat(tree.get(key("absent"))).isEqualTo(BTree.NOT_FOUND);
            String from = model.ceilingKey("k3");
            assertThat(scan(tree, "k3"))
                    .isEqualTo(new ArrayList<>(model.tailMap(from).entrySet()));
        }
    }

    @Test
    void ascendingInsertsFillPages() {
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 64, WriteBarrier.NONE)) {
            BTree tree = BTree.create(pool);
            int count = 200_000;
            byte[] key = new byte[Long.BYTES];
            MemorySegment segment = MemorySegment.ofArray(key);
            for (long i = 0; i < count; i++) {
                segment.set(ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.BIG_ENDIAN), 0, i);
                assertThat(tree.insert(segment, i)).isTrue();
            }
            long cellBytes = (long) count * (Long.BYTES + Long.BYTES + Page.SLOT_SIZE);
            assertThat(store.pageCount()).isLessThan(cellBytes / PageStore.PAGE_SIZE * 11 / 10 + 8);
            BTreeCursor cursor = tree.seek(null);
            long expected = 0;
            while (cursor.next()) {
                assertThat(cursor.value()).isEqualTo(expected++);
            }
            assertThat(expected).isEqualTo(count);
        }
    }

    @Test
    void rejectsOversizedKeysAndAcceptsMaximumOnes() {
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 16, WriteBarrier.NONE)) {
            BTree tree = BTree.create(pool);
            assertThatThrownBy(() -> tree.insert(MemorySegment.ofArray(new byte[BTree.MAX_KEY_SIZE + 1]), 1))
                    .isInstanceOf(MimirException.class)
                    .hasFieldOrPropertyWithValue("sqlState", "54000");
            Random random = new Random(3);
            List<byte[]> keys = new ArrayList<>();
            for (int i = 0; i < 300; i++) {
                byte[] key = new byte[BTree.MAX_KEY_SIZE];
                random.nextBytes(key);
                keys.add(key);
                assertThat(tree.insert(MemorySegment.ofArray(key), i)).isTrue();
            }
            for (int i = 0; i < keys.size(); i++) {
                assertThat(tree.get(MemorySegment.ofArray(keys.get(i)))).isEqualTo(i);
            }
        }
    }

    @Test
    void concurrentWritersAndReadersAgree() throws Exception {
        int threads = 8;
        int perThread = 20_000;
        try (FilePageStore store = FilePageStore.open(dir.resolve("data"));
                BufferPool pool = new BufferPool(store, 256, WriteBarrier.NONE)) {
            BTree tree = BTree.create(pool);
            try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
                List<Future<?>> futures = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    int thread = t;
                    futures.add(executor.submit(() -> writeAndRead(tree, thread, perThread)));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
            }
            List<Map.Entry<String, Long>> all = scan(tree, null);
            assertThat(all).hasSize(threads * perThread);
            assertThat(all).isSortedAccordingTo(Map.Entry.comparingByKey());
        }
    }

    private static void writeAndRead(BTree tree, int thread, int count) {
        Random random = new Random(thread);
        for (int i = 0; i < count; i++) {
            String key = String.format("%08d-%d", random.nextInt(1_000_000_000), thread) + "-" + i;
            assertThat(tree.insert(key(key), i)).isTrue();
            assertThat(tree.get(key(key))).isEqualTo(i);
            if (i % 1000 == 0) {
                BTreeCursor cursor = tree.seek(key(key));
                assertThat(cursor.next()).isTrue();
                assertThat(cursor.value()).isEqualTo(i);
            }
        }
    }

    @Test
    void aScanGivenItsBoundReadsWhatAScanWithoutOneDoes() {
        try (FilePageStore store = FilePageStore.open(dir.resolve("bounded"));
                BufferPool pool = new BufferPool(store, 64, WriteBarrier.NONE)) {
            BTree tree = BTree.create(pool);
            assertThat(upTo(tree, "a", "z", true)).isEmpty();
            Random random = new Random(7);
            for (int i = 0; i < 6000; i++) {
                int number = random.nextInt(4000);
                tree.insert(key(String.format(Locale.ROOT, "k%04d/%d", number, random.nextInt(30))), i);
            }
            assertThat(store.pageCount()).isGreaterThan(10);
            List<String> bounds = new ArrayList<>(List.of("", "a", "k", "k0", "k9999", "z", "k0000", "k3999/"));
            for (int i = 0; i < 400; i++) {
                String number = String.format(Locale.ROOT, "k%04d", random.nextInt(4100));
                bounds.add(number);
                bounds.add(number.substring(0, 2 + random.nextInt(3)));
                bounds.add(number + "/" + random.nextInt(30));
            }
            for (String bound : bounds) {
                List<String> expected = upTo(tree, bound, bound, false);
                assertThat(upTo(tree, bound, bound, true))
                        .as("prefix %s", bound)
                        .isEqualTo(expected);
                assertThat(expected).allMatch(key -> key.startsWith(bound));
                String from = bound.isEmpty() ? bound : bound.substring(0, bound.length() - 1);
                assertThat(upTo(tree, from, bound, true))
                        .as("from %s to %s", from, bound)
                        .isEqualTo(upTo(tree, from, bound, false));
            }
        }
    }

    /** The keys from a start up to a bound, read with or without telling the tree about the bound. */
    private static List<String> upTo(BTree tree, String from, String stop, boolean bounded) {
        MemorySegment bound = key(stop);
        BTreeCursor cursor = bounded ? tree.seek(key(from), bound) : tree.seek(key(from));
        List<String> keys = new ArrayList<>();
        while (cursor.next() && !cursor.past(bound)) {
            byte[] key = cursor.page()
                    .asSlice(cursor.keyOffset(), cursor.keyLength())
                    .toArray(ValueLayout.JAVA_BYTE);
            keys.add(new String(key, StandardCharsets.UTF_8) + "=" + cursor.value());
        }
        return keys;
    }

    private static MemorySegment key(String key) {
        return MemorySegment.ofArray(key.getBytes(StandardCharsets.UTF_8));
    }

    private static List<Map.Entry<String, Long>> scan(BTree tree, @Nullable String from) {
        List<Map.Entry<String, Long>> result = new ArrayList<>();
        BTreeCursor cursor = tree.seek(from == null ? null : key(from));
        while (cursor.next()) {
            byte[] bytes = cursor.page()
                    .asSlice(cursor.keyOffset(), cursor.keyLength())
                    .toArray(ValueLayout.JAVA_BYTE);
            result.add(Map.entry(new String(bytes, StandardCharsets.UTF_8), cursor.value()));
        }
        return result;
    }
}
