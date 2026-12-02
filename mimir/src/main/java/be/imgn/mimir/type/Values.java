package be.imgn.mimir.type;

import be.imgn.mimir.TypeKind;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The runtime representation of SQL values as Java objects.
 *
 * <p>Integers of every width are {@code Long}, floating point of either width is {@code Double}, {@code NUMERIC} is
 * {@code BigDecimal}, text is {@code String}, {@code BYTEA} is {@code byte[]}, and the date and time types use
 * {@code java.time}. SQL NULL is Java {@code null}.
 */
public final class Values {

    private static final Map<Class<?>, TypeKind> KINDS = Map.of(
            Boolean.class, TypeKind.BOOLEAN,
            Long.class, TypeKind.BIGINT,
            Double.class, TypeKind.DOUBLE,
            BigDecimal.class, TypeKind.NUMERIC,
            String.class, TypeKind.TEXT,
            byte[].class, TypeKind.BYTEA,
            LocalDate.class, TypeKind.DATE,
            LocalTime.class, TypeKind.TIME,
            LocalDateTime.class, TypeKind.TIMESTAMP,
            Instant.class, TypeKind.TIMESTAMPTZ);

    private Values() {}

    /**
     * Converts a value supplied from outside, such as a statement parameter, to the runtime representation.
     *
     * @param value any supported Java value, or null; an {@code OffsetDateTime} is kept as it is until it is cast,
     *     because whether its local time or its instant is meant depends on the type it is used as
     * @return the normalised value
     * @throws IllegalArgumentException if the class of the value is not supported
     */
    public static @Nullable Object normalize(@Nullable Object value) {
        if (value == null || isRuntimeValue(value)) {
            return value;
        }
        if (value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        if (value instanceof Float f) {
            return f.doubleValue();
        }
        if (value instanceof BigInteger big) {
            return new BigDecimal(big);
        }
        throw new IllegalArgumentException(
                "unsupported parameter type " + value.getClass().getName());
    }

    private static boolean isRuntimeValue(Object value) {
        return KINDS.containsKey(value.getClass()) || value instanceof UUID || value instanceof OffsetDateTime;
    }

    /**
     * Returns the type family a runtime value belongs to.
     *
     * @param value a non-null runtime value
     * @return its kind; integers report {@code BIGINT} and floats {@code DOUBLE}
     */
    public static TypeKind kindOf(Object value) {
        if (value instanceof OffsetDateTime) {
            return TypeKind.TIMESTAMPTZ;
        }
        TypeKind kind = KINDS.get(value.getClass());
        return kind == null ? TypeKind.UUID : kind;
    }

    /**
     * Compares two non-null values of the same type family.
     *
     * @param left the first value
     * @param right the second value
     * @return a negative, zero or positive number as in {@link Comparable}
     */
    @SuppressWarnings("unchecked")
    public static int compare(Object left, Object right) {
        if (left instanceof byte[] bytes) {
            return Arrays.compareUnsigned(bytes, (byte[]) right);
        }
        return ((Comparable<Object>) left).compareTo(right);
    }

    /**
     * Tells whether two non-null values of the same type family are equal in the SQL sense.
     *
     * @param left the first value
     * @param right the second value
     * @return whether they are equal; numerics compare by value, ignoring scale
     */
    public static boolean equal(Object left, Object right) {
        return compare(left, right) == 0;
    }
}
