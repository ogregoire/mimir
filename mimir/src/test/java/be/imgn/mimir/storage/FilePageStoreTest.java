package be.imgn.mimir.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FilePageStoreTest {

    @TempDir
    Path dir;

    @Test
    void pagesSurviveReopen() {
        Path file = dir.resolve("data");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment page = arena.allocate(PageStore.PAGE_SIZE);
            try (FilePageStore store = FilePageStore.open(file)) {
                assertThat(store.pageCount()).isZero();
                assertThat(store.allocate()).isZero();
                assertThat(store.allocate()).isEqualTo(1);
                page.fill((byte) 7);
                store.write(1, page);
                store.sync();
            }
            try (FilePageStore store = FilePageStore.open(file)) {
                assertThat(store.pageCount()).isEqualTo(2);
                page.fill((byte) 1);
                store.read(1, page);
                assertThat(page.get(ValueLayout.JAVA_BYTE, 0)).isEqualTo((byte) 7);
                assertThat(page.get(ValueLayout.JAVA_BYTE, PageStore.PAGE_SIZE - 1))
                        .isEqualTo((byte) 7);
                store.read(0, page);
                assertThat(page.get(ValueLayout.JAVA_BYTE, 0)).isZero();
            }
        }
    }

    @Test
    void allocatedButUnwrittenPageReadsAsZeros() {
        try (Arena arena = Arena.ofConfined();
                FilePageStore store = FilePageStore.open(dir.resolve("data"))) {
            MemorySegment page = arena.allocate(PageStore.PAGE_SIZE);
            page.fill((byte) 9);
            store.read(store.allocate(), page);
            assertThat(page.mismatch(arena.allocate(PageStore.PAGE_SIZE))).isEqualTo(-1);
        }
    }

    @Test
    void rejectsUnknownPagesAndWrongSizes() {
        try (Arena arena = Arena.ofConfined();
                FilePageStore store = FilePageStore.open(dir.resolve("data"))) {
            MemorySegment page = arena.allocate(PageStore.PAGE_SIZE);
            assertThatIllegalArgumentException().isThrownBy(() -> store.read(0, page));
            store.allocate();
            assertThatIllegalArgumentException().isThrownBy(() -> store.write(0, arena.allocate(16)));
        }
    }

    @Test
    void ignoresATornLastPage() throws IOException {
        Path file = dir.resolve("data");
        Files.write(file, new byte[PageStore.PAGE_SIZE + 100]);
        try (FilePageStore store = FilePageStore.open(file)) {
            assertThat(store.pageCount()).isEqualTo(1);
            store.ensure(4);
            assertThat(store.pageCount()).isEqualTo(5);
            store.ensure(2);
            assertThat(store.pageCount()).isEqualTo(5);
        }
    }
}
