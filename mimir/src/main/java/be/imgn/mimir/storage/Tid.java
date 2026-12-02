package be.imgn.mimir.storage;

/** Tuple identifiers: a page id and a slot packed into a {@code long}. */
public final class Tid {

    private static final int SLOT_BITS = 16;
    private static final long SLOT_MASK = (1L << SLOT_BITS) - 1;

    private Tid() {}

    /**
     * Packs a tuple identifier.
     *
     * @param pageId the page holding the tuple
     * @param slot the slot of the tuple in that page
     * @return the tuple identifier
     */
    public static long of(long pageId, int slot) {
        return (pageId << SLOT_BITS) | slot;
    }

    /**
     * Extracts the page id.
     *
     * @param tid a tuple identifier
     * @return the page holding the tuple
     */
    public static long page(long tid) {
        return tid >>> SLOT_BITS;
    }

    /**
     * Extracts the slot.
     *
     * @param tid a tuple identifier
     * @return the slot of the tuple in its page
     */
    public static int slot(long tid) {
        return (int) (tid & SLOT_MASK);
    }
}
