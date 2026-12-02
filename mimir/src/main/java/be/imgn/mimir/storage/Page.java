package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;
import java.util.zip.CRC32C;

/**
 * The slotted page layout shared by heap and index pages, as static accessors over a page segment.
 *
 * <p>A page is a {@value #HEADER_SIZE}-byte header, a slot directory growing upwards and item data growing downwards
 * from the end. A slot is the offset and length of its item; offset zero marks a free slot. Removing an item leaves a
 * hole that {@link #compact(MemorySegment)} reclaims when the contiguous free space runs out. Callers hold the frame
 * latch.
 */
public final class Page {

    /** The size of the page header. */
    public static final int HEADER_SIZE = 40;

    /** The size of one slot directory entry. */
    public static final int SLOT_SIZE = 4;

    /** The largest item a page can hold. */
    public static final int MAX_ITEM_SIZE = PageStore.PAGE_SIZE - HEADER_SIZE - SLOT_SIZE;

    /** Returned when an item does not fit. */
    public static final int NO_SPACE = -1;

    /** Page type: heap page. */
    public static final byte TYPE_HEAP = 1;

    /** Page type: B+tree leaf. */
    public static final byte TYPE_LEAF = 2;

    /** Page type: B+tree inner node. */
    public static final byte TYPE_INNER = 3;

    /** Page type: the database meta page. */
    public static final byte TYPE_META = 4;

    /** The value of {@link #link(MemorySegment)} when there is no linked page. */
    public static final long NO_LINK = -1L;

    private static final long LSN = 0;
    private static final long CHECKSUM = 8;
    private static final long TYPE = 12;
    private static final long LEVEL = 13;
    private static final long SLOT_COUNT = 14;
    private static final long UPPER = 16;
    private static final long GARBAGE = 18;
    private static final long FREE_SLOTS = 20;
    private static final long LINK = 24;
    private static final long AUX = 32;
    private static final long SLOT_LENGTH = 2;

    private Page() {}

    /**
     * Formats a page as empty.
     *
     * @param page the page
     * @param type one of the {@code TYPE_} constants
     */
    public static void init(MemorySegment page, byte type) {
        page.asSlice(0, HEADER_SIZE).fill((byte) 0);
        page.set(Mem.BYTE, TYPE, type);
        Mem.u16(page, UPPER, PageStore.PAGE_SIZE);
        page.set(Mem.LONG, LINK, NO_LINK);
        page.set(Mem.LONG, AUX, NO_LINK);
    }

    /**
     * Computes the checksum of a page: the CRC32C of everything but the checksum field.
     *
     * @param page the page
     * @return the checksum
     */
    public static int checksum(MemorySegment page) {
        CRC32C crc = new CRC32C();
        crc.update(page.asSlice(0, CHECKSUM).asByteBuffer());
        crc.update(page.asSlice(TYPE).asByteBuffer());
        return (int) crc.getValue();
    }

    /**
     * Stores the checksum of a page in its header, as the last step before the page is written.
     *
     * @param page the page
     */
    public static void seal(MemorySegment page) {
        page.set(Mem.INT, CHECKSUM, checksum(page));
    }

    /**
     * Tells whether a page read from a store is intact: its checksum matches, or it was never written and is all zeros.
     *
     * @param page the page
     * @return whether the content can be trusted
     */
    public static boolean intact(MemorySegment page) {
        return page.get(Mem.INT, CHECKSUM) == checksum(page)
                || page.mismatch(MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE])) < 0;
    }

    /**
     * Returns the log sequence number of the last change to the page.
     *
     * @param page the page
     * @return the LSN
     */
    public static long lsn(MemorySegment page) {
        return page.get(Mem.LONG, LSN);
    }

    /**
     * Sets the log sequence number of the last change to the page.
     *
     * @param page the page
     * @param lsn the LSN
     */
    public static void lsn(MemorySegment page, long lsn) {
        page.set(Mem.LONG, LSN, lsn);
    }

    /**
     * Returns the page type.
     *
     * @param page the page
     * @return one of the {@code TYPE_} constants
     */
    public static byte type(MemorySegment page) {
        return page.get(Mem.BYTE, TYPE);
    }

    /**
     * Returns the height of a B+tree node above the leaves.
     *
     * @param page the page
     * @return zero for a leaf, one for the parent of leaves, and so on
     */
    public static int level(MemorySegment page) {
        return page.get(Mem.BYTE, LEVEL);
    }

    /**
     * Sets the height of a B+tree node above the leaves.
     *
     * @param page the page
     * @param level zero for a leaf
     */
    public static void level(MemorySegment page, int level) {
        page.set(Mem.BYTE, LEVEL, (byte) level);
    }

    /**
     * Returns the linked page: the next heap page, or the right sibling of a B+tree node.
     *
     * @param page the page
     * @return a page id or {@link #NO_LINK}
     */
    public static long link(MemorySegment page) {
        return page.get(Mem.LONG, LINK);
    }

    /**
     * Sets the linked page.
     *
     * @param page the page
     * @param pageId a page id or {@link #NO_LINK}
     */
    public static void link(MemorySegment page, long pageId) {
        page.set(Mem.LONG, LINK, pageId);
    }

    /**
     * Returns the auxiliary page pointer, whose meaning depends on the owner of the page.
     *
     * @param page the page
     * @return a page id or {@link #NO_LINK}
     */
    public static long aux(MemorySegment page) {
        return page.get(Mem.LONG, AUX);
    }

    /**
     * Sets the auxiliary page pointer.
     *
     * @param page the page
     * @param pageId a page id or {@link #NO_LINK}
     */
    public static void aux(MemorySegment page, long pageId) {
        page.set(Mem.LONG, AUX, pageId);
    }

    /**
     * Returns the number of slots, free ones included.
     *
     * @param page the page
     * @return the slot count
     */
    public static int slotCount(MemorySegment page) {
        return Mem.u16(page, SLOT_COUNT);
    }

    /**
     * Returns the offset of an item.
     *
     * @param page the page
     * @param slot the slot index
     * @return the item offset in the page, or zero if the slot is free
     */
    public static int offset(MemorySegment page, int slot) {
        return Mem.u16(page, slotPosition(slot));
    }

    /**
     * Returns the length of an item.
     *
     * @param page the page
     * @param slot the slot index
     * @return the item length in bytes
     */
    public static int length(MemorySegment page, int slot) {
        return Mem.u16(page, slotPosition(slot) + SLOT_LENGTH);
    }

    /**
     * Returns how many bytes a new item with a new slot can use, after compaction if needed.
     *
     * @param page the page
     * @return the usable free space
     */
    public static int freeSpace(MemorySegment page) {
        int free = Mem.u16(page, UPPER) - lower(page) + Mem.u16(page, GARBAGE) - SLOT_SIZE;
        return Math.max(free, 0);
    }

    /**
     * Reserves room for an item in any slot, reusing a free slot when there is one.
     *
     * @param page the page
     * @param length the item length
     * @return the slot of the item, whose bytes the caller writes at {@link #offset}, or {@link #NO_SPACE}
     */
    public static int allocate(MemorySegment page, int length) {
        int freeSlots = Mem.u16(page, FREE_SLOTS);
        int count = slotCount(page);
        int slot = freeSlots == 0 ? count : firstFreeSlot(page, count);
        int offset = reserve(page, length, slot == count ? SLOT_SIZE : 0);
        if (offset == NO_SPACE) {
            return NO_SPACE;
        }
        if (slot == count) {
            Mem.u16(page, SLOT_COUNT, count + 1);
        } else {
            Mem.u16(page, FREE_SLOTS, freeSlots - 1);
        }
        setSlot(page, slot, offset, length);
        return slot;
    }

    /**
     * Frees a slot allocated with {@link #allocate}. Other slots keep their index.
     *
     * @param page the page
     * @param slot the slot to free
     */
    public static void free(MemorySegment page, int slot) {
        if (offset(page, slot) == 0) {
            return;
        }
        Mem.u16(page, GARBAGE, Mem.u16(page, GARBAGE) + length(page, slot));
        Mem.u16(page, FREE_SLOTS, Mem.u16(page, FREE_SLOTS) + 1);
        setSlot(page, slot, 0, 0);
    }

    /**
     * Reserves room for an item at a given position, shifting later slots up by one. Used by pages that keep their
     * slots sorted.
     *
     * @param page the page
     * @param slot the position of the new slot, at most the slot count
     * @param length the item length
     * @return the offset at which the caller writes the item, or {@link #NO_SPACE}
     */
    public static int insertAt(MemorySegment page, int slot, int length) {
        int offset = reserve(page, length, SLOT_SIZE);
        if (offset == NO_SPACE) {
            return NO_SPACE;
        }
        int count = slotCount(page);
        long position = slotPosition(slot);
        MemorySegment.copy(page, position, page, position + SLOT_SIZE, (long) (count - slot) * SLOT_SIZE);
        Mem.u16(page, SLOT_COUNT, count + 1);
        setSlot(page, slot, offset, length);
        return offset;
    }

    /**
     * Removes the slot at a given position, shifting later slots down by one.
     *
     * @param page the page
     * @param slot the position of the slot to remove
     */
    public static void removeAt(MemorySegment page, int slot) {
        int count = slotCount(page);
        Mem.u16(page, GARBAGE, Mem.u16(page, GARBAGE) + length(page, slot));
        long position = slotPosition(slot);
        MemorySegment.copy(page, position + SLOT_SIZE, page, position, (long) (count - slot - 1) * SLOT_SIZE);
        Mem.u16(page, SLOT_COUNT, count - 1);
    }

    /**
     * Drops every slot from a given position on. Used when a node is split.
     *
     * @param page the page
     * @param newCount the number of slots to keep
     */
    public static void truncate(MemorySegment page, int newCount) {
        int garbage = Mem.u16(page, GARBAGE);
        for (int slot = newCount; slot < slotCount(page); slot++) {
            garbage += length(page, slot);
        }
        Mem.u16(page, GARBAGE, garbage);
        Mem.u16(page, SLOT_COUNT, newCount);
    }

    /**
     * Moves the items together to turn the holes left by removals into contiguous free space.
     *
     * @param page the page
     */
    public static void compact(MemorySegment page) {
        MemorySegment copy = MemorySegment.ofArray(new byte[PageStore.PAGE_SIZE]);
        copy.copyFrom(page);
        int upper = PageStore.PAGE_SIZE;
        int count = slotCount(page);
        for (int slot = 0; slot < count; slot++) {
            int offset = offset(copy, slot);
            if (offset != 0) {
                int length = length(copy, slot);
                upper -= length;
                MemorySegment.copy(copy, offset, page, upper, length);
                setSlot(page, slot, upper, length);
            }
        }
        Mem.u16(page, UPPER, upper);
        Mem.u16(page, GARBAGE, 0);
    }

    private static int reserve(MemorySegment page, int length, int slotBytes) {
        int need = length + slotBytes;
        int contiguous = Mem.u16(page, UPPER) - lower(page);
        if (contiguous < need) {
            if (contiguous + Mem.u16(page, GARBAGE) < need) {
                return NO_SPACE;
            }
            compact(page);
        }
        int upper = Mem.u16(page, UPPER) - length;
        Mem.u16(page, UPPER, upper);
        return upper;
    }

    private static int firstFreeSlot(MemorySegment page, int count) {
        int slot = 0;
        while (slot < count && offset(page, slot) != 0) {
            slot++;
        }
        return slot;
    }

    private static int lower(MemorySegment page) {
        return HEADER_SIZE + slotCount(page) * SLOT_SIZE;
    }

    private static long slotPosition(int slot) {
        return HEADER_SIZE + (long) slot * SLOT_SIZE;
    }

    private static void setSlot(MemorySegment page, int slot, int offset, int length) {
        long position = slotPosition(slot);
        Mem.u16(page, position, offset);
        Mem.u16(page, position + SLOT_LENGTH, length);
    }
}
