package be.imgn.mimir.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PageTest {

    private final MemorySegment page = MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);

    @Test
    void newPageIsEmpty() {
        Page.init(page, Page.TYPE_HEAP);

        assertThat(Page.type(page)).isEqualTo(Page.TYPE_HEAP);
        assertThat(Page.slotCount(page)).isZero();
        assertThat(Page.link(page)).isEqualTo(Page.NO_LINK);
        assertThat(Page.freeSpace(page)).isEqualTo(Page.MAX_ITEM_SIZE);
    }

    @Test
    void headerFieldsRoundTrip() {
        Page.init(page, Page.TYPE_LEAF);
        Page.lsn(page, 123456789012L);
        Page.link(page, 42);
        Page.aux(page, 43);

        assertThat(Page.lsn(page)).isEqualTo(123456789012L);
        assertThat(Page.link(page)).isEqualTo(42);
        assertThat(Page.aux(page)).isEqualTo(43);
    }

    @Test
    void allocateReusesFreedSlotsAndCompacts() {
        Page.init(page, Page.TYPE_HEAP);
        int a = put("aaaa");
        int b = put("bbbbbbbb");
        int c = put("cc");
        Page.free(page, b);

        assertThat(Page.offset(page, b)).isZero();
        assertThat(put("dddddddddddd")).isEqualTo(b);
        assertThat(get(a)).isEqualTo("aaaa");
        assertThat(get(b)).isEqualTo("dddddddddddd");
        assertThat(get(c)).isEqualTo("cc");
    }

    @Test
    void fullPageRejectsThenAcceptsAfterFree() {
        Page.init(page, Page.TYPE_HEAP);
        String item = "x".repeat(1000);
        List<Integer> slots = new ArrayList<>();
        int slot = put(item);
        while (slot != Page.NO_SPACE) {
            slots.add(slot);
            slot = put(item);
        }
        assertThat(slots).hasSize(8);

        Page.free(page, slots.get(3));
        assertThat(put(item)).isEqualTo(slots.get(3));
        for (int s : slots) {
            assertThat(get(s)).isEqualTo(item);
        }
    }

    @Test
    void maximumItemFits() {
        Page.init(page, Page.TYPE_HEAP);

        assertThat(Page.allocate(page, Page.MAX_ITEM_SIZE + 1)).isEqualTo(Page.NO_SPACE);
        assertThat(Page.allocate(page, Page.MAX_ITEM_SIZE)).isZero();
        assertThat(Page.freeSpace(page)).isZero();
    }

    @Test
    void sortedInsertAndRemoveMatchModel() {
        Page.init(page, Page.TYPE_LEAF);
        List<String> model = new ArrayList<>();
        Random random = new Random(7);
        for (int i = 0; i < 20_000; i++) {
            if (model.isEmpty() || random.nextInt(3) != 0) {
                String item = "item-" + i + "-" + "z".repeat(random.nextInt(40));
                int position = random.nextInt(model.size() + 1);
                byte[] bytes = item.getBytes(StandardCharsets.UTF_8);
                int offset = Page.insertAt(page, position, bytes.length);
                if (offset != Page.NO_SPACE) {
                    MemorySegment.copy(MemorySegment.ofArray(bytes), 0, page, offset, bytes.length);
                    model.add(position, item);
                }
            } else {
                int position = random.nextInt(model.size());
                Page.removeAt(page, position);
                model.remove(position);
            }
        }
        assertThat(Page.slotCount(page)).isEqualTo(model.size());
        for (int i = 0; i < model.size(); i++) {
            assertThat(get(i)).isEqualTo(model.get(i));
        }
        Page.truncate(page, model.size() / 2);
        assertThat(Page.slotCount(page)).isEqualTo(model.size() / 2);
        assertThat(get(0)).isEqualTo(model.get(0));
    }

    private int put(String item) {
        byte[] bytes = item.getBytes(StandardCharsets.UTF_8);
        int slot = Page.allocate(page, bytes.length);
        if (slot != Page.NO_SPACE) {
            MemorySegment.copy(MemorySegment.ofArray(bytes), 0, page, Page.offset(page, slot), bytes.length);
        }
        return slot;
    }

    private String get(int slot) {
        byte[] bytes =
                page.asSlice(Page.offset(page, slot), Page.length(page, slot)).toArray(ValueLayout.JAVA_BYTE);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
