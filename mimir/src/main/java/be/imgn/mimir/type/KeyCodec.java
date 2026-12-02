package be.imgn.mimir.type;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

/**
 * Encodes index keys so that comparing the bytes as unsigned compares the values.
 *
 * <p>Each column is a marker byte ({@code 0x01} for a value, {@code 0xFF} for null, so nulls sort last) followed by the
 * value: integers and times as 8 big-endian bytes with the sign bit flipped, floating point as its transformed IEEE
 * bits, text and bytes with {@code 0x00} escaped as {@code 0x00 0xFF} and terminated by {@code 0x00 0x00}. A descending
 * column has all its bytes inverted. Text therefore sorts by code point, like PostgreSQL's {@code C} collation.
 */
public final class KeyCodec {

    private static final int VALUE_MARKER = 0x01;
    private static final int NULL_MARKER = 0xFF;
    private static final int ESCAPE = 0xFF;
    private static final int BYTE_MASK = 0xFF;
    private static final int NEGATIVE = 0x40;
    private static final int ZERO = 0x80;
    private static final int POSITIVE = 0xC0;
    private static final Map<TypeKind, BiConsumer<ByteArrayOutputStream, Object>> WRITERS =
            new EnumMap<>(TypeKind.class);

    static {
        WRITERS.put(TypeKind.BOOLEAN, (out, v) -> out.write((Boolean) v ? 1 : 0));
        WRITERS.put(TypeKind.BIGINT, (out, v) -> putLong(out, (Long) v ^ Long.MIN_VALUE));
        WRITERS.put(TypeKind.DOUBLE, (out, v) -> putLong(out, sortableBits((Double) v)));
        WRITERS.put(TypeKind.NUMERIC, (out, v) -> putDecimal(out, (BigDecimal) v));
        WRITERS.put(TypeKind.TEXT, (out, v) -> putEscaped(out, ((String) v).getBytes(StandardCharsets.UTF_8)));
        WRITERS.put(TypeKind.BYTEA, (out, v) -> putEscaped(out, (byte[]) v));
        WRITERS.put(TypeKind.DATE, (out, v) -> putLong(out, ((LocalDate) v).toEpochDay() ^ Long.MIN_VALUE));
        WRITERS.put(TypeKind.TIME, (out, v) -> putLong(out, ((LocalTime) v).toNanoOfDay() ^ Long.MIN_VALUE));
        WRITERS.put(
                TypeKind.TIMESTAMP,
                (out, v) -> putLong(out, micros(((LocalDateTime) v).toInstant(ZoneOffset.UTC)) ^ Long.MIN_VALUE));
        WRITERS.put(TypeKind.TIMESTAMPTZ, (out, v) -> putLong(out, micros((Instant) v) ^ Long.MIN_VALUE));
        WRITERS.put(TypeKind.UUID, (out, v) -> {
            putLong(out, ((UUID) v).getMostSignificantBits() ^ Long.MIN_VALUE);
            putLong(out, ((UUID) v).getLeastSignificantBits() ^ Long.MIN_VALUE);
        });
    }

    private KeyCodec() {}

    /**
     * Tells whether values of a type can be index keys.
     *
     * @param kind the type family
     * @return whether an encoding exists
     */
    public static boolean supports(TypeKind kind) {
        return WRITERS.containsKey(Casts.physical(kind));
    }

    /**
     * Encodes a key.
     *
     * @param values the key column values, in key order, in their runtime representation
     * @param count the number of leading values to encode
     * @param types the key column types
     * @param descending for each key column, whether it is ordered descending
     * @return the encoded key
     * @throws MimirException if a column type cannot be indexed
     */
    public static byte[] encode(@Nullable Object[] values, int count, DataType[] types, boolean[] descending) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < count; i++) {
            int start = out.size();
            Object value = values[i];
            if (value == null) {
                out.write(NULL_MARKER);
            } else {
                out.write(VALUE_MARKER);
                writer(types[i]).accept(out, value);
            }
            if (descending[i]) {
                out = inverted(out, start);
            }
        }
        return out.toByteArray();
    }

    /**
     * Appends a tuple identifier to a key, making the entry unique.
     *
     * @param key an encoded key
     * @param tid the tuple identifier
     * @return the key followed by the big-endian tuple identifier
     */
    public static byte[] withTid(byte[] key, long tid) {
        return ByteBuffer.allocate(key.length + Long.BYTES)
                .put(key)
                .putLong(tid)
                .array();
    }

    private static BiConsumer<ByteArrayOutputStream, Object> writer(DataType type) {
        BiConsumer<ByteArrayOutputStream, Object> writer = WRITERS.get(Casts.physical(type.kind()));
        if (writer == null) {
            throw new MimirException(
                    SqlState.FEATURE_NOT_SUPPORTED, "columns of type " + type.kind() + " cannot be indexed yet");
        }
        return writer;
    }

    private static ByteArrayOutputStream inverted(ByteArrayOutputStream out, int from) {
        byte[] bytes = out.toByteArray();
        ByteArrayOutputStream result = new ByteArrayOutputStream(bytes.length);
        result.write(bytes, 0, from);
        for (int i = from; i < bytes.length; i++) {
            result.write(~bytes[i] & BYTE_MASK);
        }
        return result;
    }

    private static void putLong(ByteArrayOutputStream out, long value) {
        for (int shift = Long.SIZE - Byte.SIZE; shift >= 0; shift -= Byte.SIZE) {
            out.write((int) (value >>> shift) & BYTE_MASK);
        }
    }

    private static void putEscaped(ByteArrayOutputStream out, byte[] bytes) {
        for (byte b : bytes) {
            out.write(b);
            if (b == 0) {
                out.write(ESCAPE);
            }
        }
        out.write(0);
        out.write(0);
    }

    /**
     * Writes a decimal as a sign byte, then for non-zero values the decimal exponent and the significant digits of
     * {@code 0.digits × 10^exponent}, all inverted for negative values.
     */
    private static void putDecimal(ByteArrayOutputStream out, BigDecimal value) {
        BigDecimal normal = value.stripTrailingZeros();
        int sign = normal.signum();
        out.write(sign < 0 ? NEGATIVE : sign == 0 ? ZERO : POSITIVE);
        if (sign == 0) {
            return;
        }
        int start = out.size();
        long exponent = (long) normal.precision() - normal.scale();
        putLong(out, exponent ^ Long.MIN_VALUE);
        byte[] digits = normal.unscaledValue().abs().toString().getBytes(StandardCharsets.US_ASCII);
        out.write(digits, 0, digits.length);
        out.write(0);
        if (sign < 0) {
            byte[] bytes = out.toByteArray();
            out.reset();
            out.write(bytes, 0, start);
            for (int i = start; i < bytes.length; i++) {
                out.write(~bytes[i] & BYTE_MASK);
            }
        }
    }

    private static long sortableBits(double value) {
        long bits = Double.doubleToLongBits(value == 0 ? 0.0 : value);
        return bits >= 0 ? bits ^ Long.MIN_VALUE : ~bits;
    }

    private static long micros(Instant instant) {
        return ChronoUnit.MICROS.between(Instant.EPOCH, instant);
    }
}
