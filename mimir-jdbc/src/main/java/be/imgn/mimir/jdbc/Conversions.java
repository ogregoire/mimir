package be.imgn.mimir.jdbc;

import be.imgn.mimir.TypeKind;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.Calendar;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Converts between the values the engine works with and the types JDBC asks for.
 *
 * <p>The engine hands out {@code Long} for every integer type, {@code Double} for both floating-point types,
 * {@code BigDecimal}, {@code String}, {@code Boolean}, {@code byte[]}, {@code LocalDate}, {@code LocalTime},
 * {@code LocalDateTime} ({@code TIMESTAMP}), {@code Instant} ({@code TIMESTAMPTZ}) and {@code UUID}. Conversions go by
 * the class of the value, because the declared type of a column can differ from what it holds (a parameter that is
 * selected back, for instance); the declared type only decides how integers and floats are narrowed.
 *
 * <p>A time zone is needed wherever a date-time without zone meets a point in time: it is the zone of the
 * {@code Calendar} a caller passed, or the default zone of the JVM.
 */
final class Conversions {

    private static final int FRACTION_DIGITS = 6;
    private static final DateTimeFormatter TIMESTAMP_TEXT = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, FRACTION_DIGITS, true)
            .toFormatter(Locale.ROOT);
    private static final Set<String> TRUE_WORDS = Set.of("true", "t", "1", "yes", "y", "on");
    private static final Set<String> FALSE_WORDS = Set.of("false", "f", "0", "no", "n", "off");
    private static final Map<Class<?>, Function<Object, Object>> PARAMETERS = new LinkedHashMap<>();
    private static final Map<Class<?>, Target<?>> TARGETS = new LinkedHashMap<>();
    private static final Map<Class<?>, Function<Object, String>> TEXTS = Map.of(
            BigDecimal.class, v -> ((BigDecimal) v).toPlainString(),
            byte[].class, v -> "\\x" + HexFormat.of().formatHex((byte[]) v),
            LocalTime.class, v -> DateTimeFormatter.ISO_LOCAL_TIME.format((LocalTime) v),
            LocalDateTime.class, v -> TIMESTAMP_TEXT.format((LocalDateTime) v),
            Instant.class, v -> instantText((Instant) v));
    private static final Map<Class<?>, Target<?>> STANDARD = Map.of(
            LocalDate.class, Conversions::toDate,
            LocalTime.class, Conversions::toTime,
            LocalDateTime.class, Conversions::toTimestamp,
            Instant.class, (v, zone) -> ((Instant) v).atOffset(ZoneOffset.UTC));

    static {
        PARAMETERS.put(Date.class, x -> ((Date) x).toLocalDate());
        PARAMETERS.put(Time.class, x -> time((Time) x));
        PARAMETERS.put(
                Calendar.class,
                x -> offset(
                        ((Calendar) x).toInstant(), ((Calendar) x).getTimeZone().toZoneId()));
        PARAMETERS.put(UtilDates.TYPE, x -> offset(UtilDates.instant(x)));
        PARAMETERS.put(ZonedDateTime.class, x -> ((ZonedDateTime) x).toOffsetDateTime());
        PARAMETERS.put(Character.class, Object::toString);
        PARAMETERS.put(Enum.class, x -> ((Enum<?>) x).name());

        target(String.class, (v, zone) -> text(v, TypeKind.UNKNOWN));
        target(Boolean.class, (v, zone) -> toBoolean(v));
        target(Byte.class, (v, zone) -> (byte) toLong(v, Byte.MIN_VALUE, Byte.MAX_VALUE, "byte"));
        target(Short.class, (v, zone) -> (short) toLong(v, Short.MIN_VALUE, Short.MAX_VALUE, "short"));
        target(Integer.class, (v, zone) -> (int) toLong(v, Integer.MIN_VALUE, Integer.MAX_VALUE, "int"));
        target(Long.class, (v, zone) -> toLong(v, Long.MIN_VALUE, Long.MAX_VALUE, "long"));
        target(Float.class, (v, zone) -> (float) toDouble(v));
        target(Double.class, (v, zone) -> toDouble(v));
        target(BigDecimal.class, (v, zone) -> toBigDecimal(v));
        target(BigInteger.class, (v, zone) -> toBigDecimal(v).toBigInteger());
        target(byte[].class, (v, zone) -> toBytes(v));
        target(LocalDate.class, Conversions::toLocalDate);
        target(LocalTime.class, Conversions::toLocalTime);
        target(LocalDateTime.class, Conversions::toLocalDateTime);
        target(Instant.class, Conversions::toInstant);
        target(OffsetDateTime.class, (v, zone) -> toInstant(v, zone).atOffset(ZoneOffset.UTC));
        target(ZonedDateTime.class, (v, zone) -> toInstant(v, zone).atZone(zone));
        target(Date.class, Conversions::toDate);
        target(Time.class, Conversions::toTime);
        target(Timestamp.class, Conversions::toTimestamp);
        target(UUID.class, (v, zone) -> toUuid(v));
    }

    private Conversions() {}

    private static <T> void target(Class<T> type, Target<T> conversion) {
        TARGETS.put(type, conversion);
    }

    // ---------------------------------------------------------------- parameters

    /** Turns a value a caller set as a parameter into one the engine accepts. */
    static @Nullable Object parameter(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        for (Map.Entry<Class<?>, Function<Object, Object>> entry : PARAMETERS.entrySet()) {
            if (entry.getKey().isInstance(value)) {
                return entry.getValue().apply(value);
            }
        }
        return value;
    }

    /** A point in time as the engine takes it: local date-time or instant, whichever the column wants. */
    static OffsetDateTime offset(Instant instant) {
        return instant.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }

    /** A point in time whose wall-clock reading is taken in a given zone. */
    static OffsetDateTime offset(Instant instant, ZoneId zone) {
        return instant.atZone(zone).toOffsetDateTime();
    }

    private static LocalTime time(Time time) {
        return Instant.ofEpochMilli(time.getTime())
                .atZone(ZoneId.systemDefault())
                .toLocalTime();
    }

    // ---------------------------------------------------------------- numbers and booleans

    static boolean toBoolean(Object value) throws SQLException {
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof Number) {
            return toBigDecimal(value).signum() != 0;
        }
        String word = value instanceof String text ? text.strip().toLowerCase(Locale.ROOT) : "";
        if (!TRUE_WORDS.contains(word) && !FALSE_WORDS.contains(word)) {
            throw Errors.conversion(value, "boolean");
        }
        return TRUE_WORDS.contains(word);
    }

    /** Converts to an integer within bounds; fractions are cut off. */
    static long toLong(Object value, long min, long max, String target) throws SQLException {
        if (value instanceof Long number) {
            if (number < min || number > max) {
                throw Errors.outOfRange(value, target);
            }
            return number;
        }
        BigDecimal exact = toBigDecimal(value);
        if (exact.compareTo(BigDecimal.valueOf(min)) < 0 || exact.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw Errors.outOfRange(value, target);
        }
        return exact.longValue();
    }

    static double toDouble(Object value) throws SQLException {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof Boolean flag) {
            return flag ? 1 : 0;
        }
        try {
            return Double.parseDouble(string(value, "double").strip());
        } catch (NumberFormatException e) {
            throw Errors.conversion(value, "double");
        }
    }

    static BigDecimal toBigDecimal(Object value) throws SQLException {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Long number) {
            return BigDecimal.valueOf(number);
        }
        if (value instanceof Boolean flag) {
            return flag ? BigDecimal.ONE : BigDecimal.ZERO;
        }
        try {
            return value instanceof Double number
                    ? BigDecimal.valueOf(number)
                    : new BigDecimal(string(value, "numeric").strip());
        } catch (NumberFormatException e) {
            throw Errors.conversion(value, "numeric");
        }
    }

    private static String string(Object value, String target) throws SQLException {
        if (value instanceof String text) {
            return text;
        }
        throw Errors.conversion(value, target);
    }

    // ---------------------------------------------------------------- text and bytes

    /**
     * Formats a value as text.
     *
     * @param kind the declared type of its column: a {@code REAL} is shown with the digits of a float
     */
    static String text(Object value, TypeKind kind) {
        if (value instanceof Double number && kind == TypeKind.REAL) {
            return Float.toString(number.floatValue());
        }
        Function<Object, String> format = TEXTS.get(value.getClass());
        return format == null ? value.toString() : format.apply(value);
    }

    private static String instantText(Instant instant) {
        return TIMESTAMP_TEXT.format(LocalDateTime.ofInstant(instant, ZoneOffset.UTC)) + "+00";
    }

    static byte[] toBytes(Object value) throws SQLException {
        if (value instanceof byte[] bytes) {
            return bytes;
        }
        return string(value, "bytes").getBytes(StandardCharsets.UTF_8);
    }

    static UUID toUuid(Object value) throws SQLException {
        if (value instanceof UUID uuid) {
            return uuid;
        }
        try {
            return UUID.fromString(string(value, "uuid").strip());
        } catch (IllegalArgumentException e) {
            throw Errors.conversion(value, "uuid");
        }
    }

    // ---------------------------------------------------------------- dates and times

    static LocalDateTime toLocalDateTime(Object value, ZoneId zone) throws SQLException {
        if (value instanceof LocalDateTime dateTime) {
            return dateTime;
        }
        if (value instanceof LocalDate date) {
            return date.atStartOfDay();
        }
        if (value instanceof Instant || value instanceof OffsetDateTime) {
            return LocalDateTime.ofInstant(toInstant(value, zone), zone);
        }
        try {
            return LocalDateTime.parse(string(value, "timestamp").strip().replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            throw Errors.conversion(value, "timestamp");
        }
    }

    static Instant toInstant(Object value, ZoneId zone) throws SQLException {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime moment) {
            return moment.toInstant();
        }
        return toLocalDateTime(value, zone).atZone(zone).toInstant();
    }

    static LocalDate toLocalDate(Object value, ZoneId zone) throws SQLException {
        if (value instanceof LocalDate date) {
            return date;
        }
        try {
            return value instanceof String text
                    ? LocalDate.parse(text.strip())
                    : toLocalDateTime(value, zone).toLocalDate();
        } catch (DateTimeParseException e) {
            throw Errors.conversion(value, "date");
        }
    }

    static LocalTime toLocalTime(Object value, ZoneId zone) throws SQLException {
        if (value instanceof LocalTime time) {
            return time;
        }
        try {
            return value instanceof String text
                    ? LocalTime.parse(text.strip())
                    : toLocalDateTime(value, zone).toLocalTime();
        } catch (DateTimeParseException e) {
            throw Errors.conversion(value, "time");
        }
    }

    /** A {@code java.sql.Timestamp} for the point in time a value means, read in a zone if it has none itself. */
    static Timestamp toTimestamp(Object value, ZoneId zone) throws SQLException {
        return Timestamp.from(toInstant(value, zone));
    }

    /** A {@code java.sql.Date} for midnight of a value's day in a zone. */
    static Date toDate(Object value, ZoneId zone) throws SQLException {
        return new Date(toLocalDate(value, zone).atStartOfDay(zone).toInstant().toEpochMilli());
    }

    /** A {@code java.sql.Time} for a value's time of day in a zone, on 1970-01-01, to the millisecond. */
    static Time toTime(Object value, ZoneId zone) throws SQLException {
        LocalDateTime onEpochDay = LocalDate.EPOCH.atTime(toLocalTime(value, zone));
        return new Time(onEpochDay.atZone(zone).toInstant().toEpochMilli());
    }

    // ---------------------------------------------------------------- objects

    /**
     * Returns a value as the class JDBC prescribes for its type.
     *
     * @param kind the declared type of its column, which narrows integers and floats
     */
    static Object object(Object value, TypeKind kind) throws SQLException {
        if (value instanceof Long number && (kind == TypeKind.INTEGER || kind == TypeKind.SMALLINT)) {
            return (int) toLong(number, Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
        }
        if (value instanceof Double number && kind == TypeKind.REAL) {
            return number.floatValue();
        }
        Target<?> standard = STANDARD.get(value.getClass());
        return standard == null ? value : standard.convert(value, ZoneId.systemDefault());
    }

    /** Returns a value as an instance of a class the caller asked for. */
    static <T> T object(Object value, Class<T> type, TypeKind kind) throws SQLException {
        if (type == Object.class) {
            return type.cast(object(value, kind));
        }
        if (type == String.class) {
            return type.cast(text(value, kind));
        }
        Target<?> target = TARGETS.get(type);
        if (target == null) {
            throw Errors.unsupported("conversion to " + type.getName());
        }
        return type.cast(target.convert(value, ZoneId.systemDefault()));
    }

    /** A conversion of an engine value to one Java class. */
    @FunctionalInterface
    private interface Target<T> {
        T convert(Object value, ZoneId zone) throws SQLException;
    }
}
