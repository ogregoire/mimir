package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;

/**
 * B+tree node layout over a slotted {@link Page} whose slots are sorted by key.
 *
 * <p>A cell is a key followed by an 8-byte value: the payload in a leaf, a child page id in an inner node. In an inner
 * node the child of a cell holds the keys greater than or equal to the cell's key, and {@link Page#aux} points to the
 * child holding the keys below the first cell.
 */
final class Node {

    static final int VALUE_SIZE = Long.BYTES;

    private Node() {}

    /**
     * Binary search for a key.
     *
     * @return the slot of the key if present, otherwise {@code -(insertion slot) - 1}
     */
    static int search(MemorySegment page, MemorySegment key) {
        int low = 0;
        int high = Page.slotCount(page) - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            int order = compare(page, Page.offset(page, mid), keyLength(page, mid), key);
            if (order < 0) {
                low = mid + 1;
            } else if (order > 0) {
                high = mid - 1;
            } else {
                return mid;
            }
        }
        return -low - 1;
    }

    /** Tells whether a key sorts after every key that starts with the bytes of a bound. */
    static boolean past(MemorySegment page, long offset, int keyLength, MemorySegment stop) {
        long length = Math.min(keyLength, stop.byteSize());
        long mismatch = MemorySegment.mismatch(page, offset, offset + length, stop, 0, length);
        return mismatch >= 0
                && Byte.toUnsignedInt(page.get(Mem.BYTE, offset + mismatch))
                        > Byte.toUnsignedInt(stop.get(Mem.BYTE, mismatch));
    }

    /** Returns the insertion slot encoded by a negative {@link #search} result, or the slot. */
    static int position(int searchResult) {
        return searchResult >= 0 ? searchResult : -searchResult - 1;
    }

    /** Returns the child of an inner node to follow for a key. */
    static long childFor(MemorySegment page, MemorySegment key) {
        int result = search(page, key);
        int slot = result >= 0 ? result : -result - 2;
        return slot < 0 ? Page.aux(page) : value(page, slot);
    }

    static int keyLength(MemorySegment page, int slot) {
        return Page.length(page, slot) - VALUE_SIZE;
    }

    static long value(MemorySegment page, int slot) {
        return page.get(Mem.LONG, (long) Page.offset(page, slot) + keyLength(page, slot));
    }

    /** Copies the key of a cell out of the page. */
    static MemorySegment copyKey(MemorySegment page, int slot) {
        int length = keyLength(page, slot);
        MemorySegment copy = MemorySegment.ofArray(new byte[length]);
        MemorySegment.copy(page, Page.offset(page, slot), copy, 0, length);
        return copy;
    }

    /** Inserts a cell at a slot; returns false if the page has no room. */
    static boolean insertAt(MemorySegment page, int slot, MemorySegment key, long value) {
        int keyLength = (int) key.byteSize();
        int offset = Page.insertAt(page, slot, keyLength + VALUE_SIZE);
        if (offset == Page.NO_SPACE) {
            return false;
        }
        MemorySegment.copy(key, 0, page, offset, keyLength);
        page.set(Mem.LONG, (long) offset + keyLength, value);
        return true;
    }

    /** Appends the cells {@code from..to} of one page to another, which must have room. */
    static void moveCells(MemorySegment source, int from, int to, MemorySegment target) {
        for (int slot = from; slot < to; slot++) {
            int length = Page.length(source, slot);
            int offset = Page.insertAt(target, Page.slotCount(target), length);
            MemorySegment.copy(source, Page.offset(source, slot), target, offset, length);
        }
    }

    /** Compares a stored key with a search key as unsigned bytes. */
    static int compare(MemorySegment page, int offset, int length, MemorySegment key) {
        long keyLength = key.byteSize();
        long mismatch = MemorySegment.mismatch(page, offset, (long) offset + length, key, 0, keyLength);
        if (mismatch < 0) {
            return 0;
        }
        if (mismatch == length) {
            return -1;
        }
        if (mismatch == keyLength) {
            return 1;
        }
        return Integer.compare(
                Byte.toUnsignedInt(page.get(Mem.BYTE, offset + mismatch)),
                Byte.toUnsignedInt(key.get(Mem.BYTE, mismatch)));
    }
}
