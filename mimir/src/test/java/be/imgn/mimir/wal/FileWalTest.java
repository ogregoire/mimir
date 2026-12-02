package be.imgn.mimir.wal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.MimirException;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileWalTest {

    private static final int SEGMENT = 1024;

    @TempDir
    Path dir;

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static List<String> records(FileWal wal, long from) {
        List<String> found = new ArrayList<>();
        long[] previous = {from};
        wal.read(from, (start, end, payload) -> {
            assertThat(start).isGreaterThanOrEqualTo(previous[0]);
            assertThat(end).isEqualTo(wal.start(end, payload.remaining()) + (end - start));
            previous[0] = end;
            found.add(StandardCharsets.UTF_8.decode(payload).toString());
        });
        return found;
    }

    private long segmentFiles() throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.count();
        }
    }

    @Test
    void recordsSurviveReopenAcrossSegments() throws IOException {
        List<String> expected = new ArrayList<>();
        long middle = 0;
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            assertThat(wal.end()).isEqualTo(wal.first()).isEqualTo(SEGMENT);
            for (int i = 0; i < 200; i++) {
                String text = "record-" + i + "-" + "x".repeat(i % 50);
                long end = wal.append(bytes(text));
                assertThat(end).isGreaterThan(wal.start(end, bytes(text).length));
                expected.add(text);
                if (i == 99) {
                    middle = end;
                    wal.force(end);
                }
            }
            assertThat(records(wal, wal.first())).isEqualTo(expected.subList(0, 100));
        }
        assertThat(segmentFiles()).isGreaterThan(5);
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            assertThat(records(wal, wal.first())).isEqualTo(expected);
            assertThat(records(wal, middle)).isEqualTo(expected.subList(100, 200));
            long end = wal.append(bytes("after"));
            wal.write(end);
            expected.add("after");
        }
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            assertThat(records(wal, wal.first())).isEqualTo(expected);
            wal.discardBefore(middle);
            assertThat(wal.first()).isLessThanOrEqualTo(middle).isGreaterThan(SEGMENT);
            assertThat(records(wal, middle)).isEqualTo(expected.subList(100, 201));
        }
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            assertThat(records(wal, middle)).isEqualTo(expected.subList(100, 201));
            assertThatThrownBy(() -> wal.append(new byte[SEGMENT]))
                    .isInstanceOf(MimirException.class)
                    .hasFieldOrPropertyWithValue("sqlState", "54000");
        }
    }

    @Test
    void aDamagedTailIsCutOff() throws IOException {
        long kept;
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            wal.append(bytes("one"));
            kept = wal.append(bytes("two"));
            wal.append(bytes("three"));
            wal.append(bytes("four"));
        }
        Path file;
        try (Stream<Path> files = Files.list(dir)) {
            file = files.findFirst().orElseThrow();
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.truncate(channel.size() - 2);
        }
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            assertThat(records(wal, wal.first())).containsExactly("one", "two", "three");
        }
        byte[] content = Files.readAllBytes(file);
        content[(int) (kept % SEGMENT) + 9] ^= 1;
        Files.write(file, content);
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            assertThat(wal.end()).isEqualTo(kept);
            assertThat(records(wal, wal.first())).containsExactly("one", "two");
            wal.force(wal.append(bytes("five")));
        }
        try (FileWal wal = FileWal.open(dir, SEGMENT)) {
            assertThat(records(wal, wal.first())).containsExactly("one", "two", "five");
        }
    }

    @Test
    void concurrentCommitsAreAllDurable() throws Exception {
        int threads = 8;
        int rounds = 300;
        try (FileWal wal = FileWal.open(dir, 1 << 16);
                ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int thread = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < rounds; i++) {
                        long end = wal.append(bytes(thread + ":" + i));
                        if (i % 3 == 0) {
                            wal.write(end);
                        } else {
                            wal.force(end);
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(120, TimeUnit.SECONDS);
            }
        }
        try (FileWal wal = FileWal.open(dir, 1 << 16)) {
            List<String> all = records(wal, wal.first());
            assertThat(all).hasSize(threads * rounds);
            for (int t = 0; t < threads; t++) {
                String prefix = t + ":";
                List<String> mine =
                        all.stream().filter(r -> r.startsWith(prefix)).toList();
                for (int i = 0; i < rounds; i++) {
                    assertThat(mine.get(i)).isEqualTo(prefix + i);
                }
            }
        }
    }
}
