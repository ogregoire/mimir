package be.imgn.mimir.type;

import be.imgn.mimir.DataType;
import be.imgn.mimir.TypeKind;
import java.lang.foreign.MemorySegment;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The binary format of a row: a null bitmap followed by the non-null fields in column order.
 *
 * <p>Fixed-width types use their natural little-endian width. Variable-width fields are a 32-bit length followed by the
 * bytes. The codec leaves room for a header before the row, which belongs to the transaction layer.
 */
public final class RowCodec {

    private static final int INITIAL_CAPACITY = 256;
    private static final long MICROS_PER_SECOND = 1_000_000L;
    private static final long NANOS_PER_MICRO = 1_000L;
    private static final Map<TypeKind, Field> FIELDS = new EnumMap<>(TypeKind.class);

    static {
        FIELDS.put(TypeKind.BOOLEAN, new Field((b, v) -> b.put((byte) ((Boolean) v ? 1 : 0)), b -> b.get() != 0));
        FIELDS.put(
                TypeKind.SMALLINT, new Field((b, v) -> b.putShort(((Long) v).shortValue()), b -> (long) b.getShort()));
        FIELDS.put(TypeKind.INTEGER, new Field((b, v) -> b.putInt(((Long) v).intValue()), b -> (long) b.getInt()));
        FIELDS.put(TypeKind.BIGINT, new Field((b, v) -> b.putLong((Long) v), ByteBuffer::getLong));
        FIELDS.put(
                TypeKind.REAL, new Field((b, v) -> b.putFloat(((Double) v).floatValue()), b -> (double) b.getFloat()));
        FIELDS.put(TypeKind.DOUBLE, new Field((b, v) -> b.putDouble((Double) v), ByteBuffer::getDouble));
        FIELDS.put(TypeKind.NUMERIC, new Field(RowCodec::putNumeric, RowCodec::getNumeric));
        FIELDS.put(
                TypeKind.TEXT,
                new Field(
                        (b, v) -> putBytes(b, ((String) v).getBytes(StandardCharsets.UTF_8)),
                        b -> new String(getBytes(b), StandardCharsets.UTF_8)));
        FIELDS.put(TypeKind.BYTEA, new Field((b, v) -> putBytes(b, (byte[]) v), RowCodec::getBytes));
        FIELDS.put(
                TypeKind.DATE,
                new Field(
                        (b, v) -> b.putInt((int) ((LocalDate) v).toEpochDay()), b -> LocalDate.ofEpochDay(b.getInt())));
        FIELDS.put(
                TypeKind.TIME,
                new Field((b, v) -> b.putLong(((LocalTime) v).toNanoOfDay()), b -> LocalTime.ofNanoOfDay(b.getLong())));
        FIELDS.put(
                TypeKind.TIMESTAMP,
                new Field(
                        (b, v) -> b.putLong(micros(((LocalDateTime) v).toInstant(ZoneOffset.UTC))),
                        b -> LocalDateTime.ofInstant(instant(b.getLong()), ZoneOffset.UTC)));
        FIELDS.put(
                TypeKind.TIMESTAMPTZ, new Field((b, v) -> b.putLong(micros((Instant) v)), b -> instant(b.getLong())));
        FIELDS.put(
                TypeKind.UUID,
                new Field(
                        (b, v) -> b.putLong(((UUID) v).getMostSignificantBits())
                                .putLong(((UUID) v).getLeastSignificantBits()),
                        b -> new UUID(b.getLong(), b.getLong())));
    }

    private RowCodec() {}

    /**
     * Encodes a row.
     *
     * @param row the values, in the runtime representation of their column types
     * @param types the column types
     * @param headerSize the number of zero bytes to leave before the row
     * @return the header space followed by the encoded row
     */
    public static byte[] encode(@Nullable Object[] row, DataType[] types, int headerSize) {
        int bitmap = (types.length + Byte.SIZE - 1) / Byte.SIZE;
        ByteBuffer buffer = ByteBuffer.allocate(INITIAL_CAPACITY).order(ByteOrder.LITTLE_ENDIAN);
        buffer.position(headerSize + bitmap);
        for (int i = 0; i < types.length; i++) {
            Object value = row[i];
            if (value == null) {
                int at = headerSize + i / Byte.SIZE;
                buffer.put(at, (byte) (buffer.get(at) | (1 << (i % Byte.SIZE))));
            } else {
                buffer = write(buffer, field(types[i]), value);
            }
        }
        return Arrays.copyOf(buffer.array(), buffer.position());
    }

    /**
     * Decodes a row.
     *
     * @param segment the segment holding the encoded row
     * @param offset the offset of the row, after any header
     * @param length the length of the encoded row
     * @param types the column types
     * @return the values
     */
    public static @Nullable Object[] decode(MemorySegment segment, long offset, int length, DataType[] types) {
        ByteBuffer buffer = segment.asSlice(offset, length).asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int bitmap = (types.length + Byte.SIZE - 1) / Byte.SIZE;
        buffer.position(bitmap);
        Object[] row = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            boolean isNull = (buffer.get(i / Byte.SIZE) & (1 << (i % Byte.SIZE))) != 0;
            if (!isNull) {
                row[i] = field(types[i]).reader.read(buffer);
            }
        }
        return row;
    }

    private static Field field(DataType type) {
        Field field = FIELDS.get(type.kind());
        if (field == null) {
            throw new IllegalStateException("type " + type + " cannot be stored");
        }
        return field;
    }

    /** Writes a field, growing the buffer until it fits. */
    private static ByteBuffer write(ByteBuffer buffer, Field field, Object value) {
        ByteBuffer target = buffer;
        while (true) {
            int start = target.position();
            try {
                field.writer.write(target, value);
                return target;
            } catch (BufferOverflowException e) {
                ByteBuffer larger = ByteBuffer.allocate(target.capacity() * 2).order(ByteOrder.LITTLE_ENDIAN);
                larger.put(0, target, 0, start);
                larger.position(start);
                target = larger;
            }
        }
    }

    private static void putBytes(ByteBuffer buffer, byte[] bytes) {
        buffer.putInt(bytes.length).put(bytes);
    }

    private static byte[] getBytes(ByteBuffer buffer) {
        byte[] bytes = new byte[buffer.getInt()];
        buffer.get(bytes);
        return bytes;
    }

    private static void putNumeric(ByteBuffer buffer, Object value) {
        BigDecimal decimal = (BigDecimal) value;
        buffer.putInt(decimal.scale());
        putBytes(buffer, decimal.unscaledValue().toByteArray());
    }

    private static Object getNumeric(ByteBuffer buffer) {
        int scale = buffer.getInt();
        return new BigDecimal(new BigInteger(getBytes(buffer)), scale);
    }

    private static long micros(Instant instant) {
        return ChronoUnit.MICROS.between(Instant.EPOCH, instant);
    }

    private static Instant instant(long micros) {
        return Instant.ofEpochSecond(
                Math.floorDiv(micros, MICROS_PER_SECOND), Math.floorMod(micros, MICROS_PER_SECOND) * NANOS_PER_MICRO);
    }

    @FunctionalInterface
    private interface Writer {
        void write(ByteBuffer buffer, Object value);
    }

    @FunctionalInterface
    private interface Reader {
        Object read(ByteBuffer buffer);
    }

    private record Field(Writer writer, Reader reader) {}
}
