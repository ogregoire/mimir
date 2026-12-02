package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/** Little-endian, unaligned accessors: the byte order of everything Mimir stores. */
public final class Mem {

    /** A 64-bit integer. */
    public static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    /** A 32-bit integer. */
    public static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    /** A 16-bit integer. */
    public static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    /** A byte. */
    public static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;

    private Mem() {}

    /**
     * Reads an unsigned 16-bit integer.
     *
     * @param segment the segment to read from
     * @param offset the byte offset
     * @return the value, between 0 and 65535
     */
    public static int u16(MemorySegment segment, long offset) {
        return Short.toUnsignedInt(segment.get(SHORT, offset));
    }

    /**
     * Writes an unsigned 16-bit integer.
     *
     * @param segment the segment to write to
     * @param offset the byte offset
     * @param value the value, between 0 and 65535
     */
    public static void u16(MemorySegment segment, long offset, int value) {
        segment.set(SHORT, offset, (short) value);
    }
}
