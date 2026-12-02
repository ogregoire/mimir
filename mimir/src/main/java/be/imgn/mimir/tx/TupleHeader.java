package be.imgn.mimir.tx;

import be.imgn.mimir.storage.Mem;
import java.lang.foreign.MemorySegment;

/**
 * The version information in front of every stored table row.
 *
 * <p>Layout: {@code xmin} (8 bytes), the transaction that created the version; {@code xmax} (8), the transaction that
 * deleted or replaced it, 0 if none; {@code cmin} (4) and {@code cmax} (4), the numbers of the commands that did so
 * within their transactions.
 */
public final class TupleHeader {

    /** The size of the header in bytes. */
    public static final int SIZE = 24;

    /** The value of {@code xmax} for a version nobody deleted, and of a transaction id not assigned yet. */
    public static final long NONE = 0L;

    private static final long XMIN = 0;
    private static final long XMAX = 8;
    private static final long CMIN = 16;
    private static final long CMAX = 20;

    private TupleHeader() {}

    /**
     * Writes the header of a new version.
     *
     * @param tuple the tuple bytes, starting with room for the header
     * @param xmin the creating transaction
     * @param cmin the creating command
     */
    public static void init(MemorySegment tuple, long xmin, int cmin) {
        tuple.set(Mem.LONG, XMIN, xmin);
        tuple.set(Mem.LONG, XMAX, NONE);
        tuple.set(Mem.INT, CMIN, cmin);
        tuple.set(Mem.INT, CMAX, 0);
    }

    /**
     * Reads the creating transaction.
     *
     * @param page the segment holding the tuple
     * @param offset the offset of the tuple
     * @return the transaction id
     */
    public static long xmin(MemorySegment page, long offset) {
        return page.get(Mem.LONG, offset + XMIN);
    }

    /**
     * Reads the deleting transaction.
     *
     * @param page the segment holding the tuple
     * @param offset the offset of the tuple
     * @return the transaction id, or {@link #NONE}
     */
    public static long xmax(MemorySegment page, long offset) {
        return page.get(Mem.LONG, offset + XMAX);
    }

    /**
     * Reads the creating command.
     *
     * @param page the segment holding the tuple
     * @param offset the offset of the tuple
     * @return the command number
     */
    public static int cmin(MemorySegment page, long offset) {
        return page.get(Mem.INT, offset + CMIN);
    }

    /**
     * Reads the deleting command.
     *
     * @param page the segment holding the tuple
     * @param offset the offset of the tuple
     * @return the command number, meaningless while {@code xmax} is {@link #NONE}
     */
    public static int cmax(MemorySegment page, long offset) {
        return page.get(Mem.INT, offset + CMAX);
    }

    /**
     * Marks a version as deleted, or with {@link #NONE} as live again.
     *
     * @param page the segment holding the tuple
     * @param offset the offset of the tuple
     * @param xmax the deleting transaction
     * @param cmax the deleting command
     */
    public static void delete(MemorySegment page, long offset, long xmax, int cmax) {
        page.set(Mem.LONG, offset + XMAX, xmax);
        page.set(Mem.INT, offset + CMAX, cmax);
    }
}
