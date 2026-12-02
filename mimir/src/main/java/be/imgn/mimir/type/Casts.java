package be.imgn.mimir.type;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Conversions between SQL types.
 *
 * <p>A cast is a conversion between runtime representations followed by the constraints of the target type: integer
 * range, {@code VARCHAR} length, {@code NUMERIC} precision and scale.
 */
public final class Casts {

    private static final int MICROS_DIGITS = 6;
    private static final int NANOS_DIGITS = 9;
    private static final DateTimeFormatter TIMESTAMP = new DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, MICROS_DIGITS, true)
            .toFormatter(Locale.ROOT);
    private static final DateTimeFormatter TIMESTAMP_INPUT = new DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd['T'][' ']HH:mm[:ss]")
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, NANOS_DIGITS, true)
            .toFormatter(Locale.ROOT);
    private static final Set<String> TRUE_WORDS = Set.of("t", "true", "y", "yes", "on", "1");
    private static final Set<String> FALSE_WORDS = Set.of("f", "false", "n", "no", "off", "0");

    private static final Map<TypeKind, Map<TypeKind, UnaryOperator<Object>>> CONVERTERS = new EnumMap<>(TypeKind.class);
    private static final Set<TypeKind> LOCAL_TIME_TYPES = Set.of(TypeKind.TIMESTAMP, TypeKind.DATE, TypeKind.TIME);
    private static final Map<TypeKind, BiFunction<Object, DataType, Object>> CONSTRAINTS =
            new EnumMap<>(TypeKind.class);
    private static final Map<TypeKind, TypeKind> PHYSICAL = new EnumMap<>(TypeKind.class);
    private static final Map<Class<?>, Function<Object, String>> FORMATTERS = Map.of(
            BigDecimal.class, v -> ((BigDecimal) v).toPlainString(),
            LocalDateTime.class, v -> TIMESTAMP.format((LocalDateTime) v),
            Instant.class, v -> TIMESTAMP.format(LocalDateTime.ofInstant((Instant) v, ZoneOffset.UTC)) + "+00",
            byte[].class, v -> "\\x" + HexFormat.of().formatHex((byte[]) v));

    static {
        PHYSICAL.put(TypeKind.SMALLINT, TypeKind.BIGINT);
        PHYSICAL.put(TypeKind.INTEGER, TypeKind.BIGINT);
        PHYSICAL.put(TypeKind.REAL, TypeKind.DOUBLE);

        register(TypeKind.BIGINT, TypeKind.DOUBLE, v -> ((Long) v).doubleValue());
        register(TypeKind.BIGINT, TypeKind.NUMERIC, v -> BigDecimal.valueOf((Long) v));
        register(TypeKind.BIGINT, TypeKind.BOOLEAN, v -> (Long) v != 0);
        register(TypeKind.DOUBLE, TypeKind.BIGINT, v -> toLong(BigDecimal.valueOf((Double) v)));
        register(TypeKind.DOUBLE, TypeKind.NUMERIC, v -> BigDecimal.valueOf((Double) v));
        register(TypeKind.NUMERIC, TypeKind.BIGINT, v -> toLong((BigDecimal) v));
        register(TypeKind.NUMERIC, TypeKind.DOUBLE, v -> ((BigDecimal) v).doubleValue());
        register(TypeKind.BOOLEAN, TypeKind.BIGINT, v -> (Boolean) v ? 1L : 0L);
        register(TypeKind.DATE, TypeKind.TIMESTAMP, v -> ((LocalDate) v).atStartOfDay());
        register(
                TypeKind.DATE,
                TypeKind.TIMESTAMPTZ,
                v -> ((LocalDate) v).atStartOfDay().toInstant(ZoneOffset.UTC));
        register(TypeKind.TIMESTAMP, TypeKind.DATE, v -> ((LocalDateTime) v).toLocalDate());
        register(TypeKind.TIMESTAMP, TypeKind.TIME, v -> ((LocalDateTime) v).toLocalTime());
        register(TypeKind.TIMESTAMP, TypeKind.TIMESTAMPTZ, v -> ((LocalDateTime) v).toInstant(ZoneOffset.UTC));
        register(TypeKind.TIMESTAMPTZ, TypeKind.TIMESTAMP, v -> LocalDateTime.ofInstant((Instant) v, ZoneOffset.UTC));
        register(
                TypeKind.TIMESTAMPTZ,
                TypeKind.DATE,
                v -> LocalDateTime.ofInstant((Instant) v, ZoneOffset.UTC).toLocalDate());

        for (TypeKind kind : TypeKind.values()) {
            if (kind != TypeKind.UNKNOWN && physical(kind) == kind) {
                register(kind, kind, v -> v);
                register(kind, TypeKind.TEXT, Casts::format);
            }
        }
        parser(TypeKind.BIGINT, s -> Long.parseLong(s.strip()));
        parser(TypeKind.DOUBLE, s -> Double.parseDouble(s.strip()));
        parser(TypeKind.NUMERIC, s -> new BigDecimal(s.strip()));
        parser(TypeKind.BOOLEAN, Casts::parseBoolean);
        parser(TypeKind.DATE, s -> LocalDate.parse(s.strip()));
        parser(TypeKind.TIME, s -> LocalTime.parse(s.strip()));
        parser(TypeKind.TIMESTAMP, s -> LocalDateTime.parse(s.strip(), TIMESTAMP_INPUT));
        parser(TypeKind.TIMESTAMPTZ, Casts::parseInstant);
        parser(TypeKind.UUID, s -> UUID.fromString(s.strip()));
        parser(TypeKind.BYTEA, Casts::parseBytes);

        CONSTRAINTS.put(TypeKind.SMALLINT, (v, t) -> range((Long) v, Short.MIN_VALUE, Short.MAX_VALUE, "smallint"));
        CONSTRAINTS.put(TypeKind.INTEGER, (v, t) -> range((Long) v, Integer.MIN_VALUE, Integer.MAX_VALUE, "integer"));
        CONSTRAINTS.put(TypeKind.REAL, (v, t) -> (double) ((Double) v).floatValue());
        CONSTRAINTS.put(TypeKind.TEXT, Casts::limitLength);
        CONSTRAINTS.put(TypeKind.NUMERIC, Casts::limitPrecision);
    }

    private Casts() {}

    /**
     * Tells whether values of one type can be cast to another.
     *
     * @param from the source type family
     * @param to the target type family
     * @return whether a conversion exists
     */
    public static boolean exists(TypeKind from, TypeKind to) {
        if (from == TypeKind.UNKNOWN) {
            return true;
        }
        Map<TypeKind, UnaryOperator<Object>> targets = CONVERTERS.get(physical(from));
        return targets != null && targets.containsKey(physical(to));
    }

    /**
     * Casts a non-null runtime value to a type.
     *
     * @param value the value
     * @param to the target type
     * @return the converted value, in the runtime representation of {@code to}
     * @throws MimirException if the value cannot be converted or violates the target's constraints
     */
    public static Object cast(Object value, DataType to) {
        Object given = value instanceof OffsetDateTime moment ? resolve(moment, to.kind()) : value;
        TypeKind from = Values.kindOf(given);
        TypeKind target = physical(to.kind());
        Object converted = given;
        if (from != target) {
            Map<TypeKind, UnaryOperator<Object>> targets = CONVERTERS.get(from);
            UnaryOperator<Object> converter = targets == null ? null : targets.get(target);
            if (converter == null) {
                throw new MimirException(SqlState.CANNOT_COERCE, "cannot cast type " + from + " to " + to.kind());
            }
            converted = converter.apply(given);
        }
        BiFunction<Object, DataType, Object> constraint = CONSTRAINTS.get(to.kind());
        return constraint == null ? converted : constraint.apply(converted, to);
    }

    /**
     * Turns a date-time with an offset, as a client may pass for a parameter, into a runtime value: its instant when it
     * is used as {@code TIMESTAMPTZ} or as text, its local date-time for the types without a time zone.
     */
    private static Object resolve(OffsetDateTime moment, TypeKind target) {
        return LOCAL_TIME_TYPES.contains(target) ? moment.toLocalDateTime() : moment.toInstant();
    }

    /**
     * Returns the type family whose runtime representation a type shares.
     *
     * @param kind a type family
     * @return {@code BIGINT} for integers, {@code DOUBLE} for floats, otherwise {@code kind}
     */
    public static TypeKind physical(TypeKind kind) {
        return PHYSICAL.getOrDefault(kind, kind);
    }

    /**
     * Renders a non-null runtime value as text, as a cast to {@code TEXT} does.
     *
     * @param value the value
     * @return its text form
     */
    public static String format(Object value) {
        Function<Object, String> formatter = FORMATTERS.get(value.getClass());
        return formatter == null ? value.toString() : formatter.apply(value);
    }

    private static void register(TypeKind from, TypeKind to, UnaryOperator<Object> converter) {
        CONVERTERS.computeIfAbsent(from, k -> new EnumMap<>(TypeKind.class)).put(to, converter);
    }

    private static void parser(TypeKind to, Function<String, Object> parser) {
        register(TypeKind.TEXT, to, value -> {
            try {
                return parser.apply((String) value);
            } catch (IllegalArgumentException | DateTimeException | ArithmeticException e) {
                throw new MimirException(
                        SqlState.INVALID_TEXT_REPRESENTATION,
                        "invalid input syntax for type " + to.name().toLowerCase(Locale.ROOT) + ": \"" + value + "\"",
                        e);
            }
        });
    }

    private static Object parseBoolean(String text) {
        String word = text.strip().toLowerCase(Locale.ROOT);
        if (TRUE_WORDS.contains(word)) {
            return true;
        }
        if (FALSE_WORDS.contains(word)) {
            return false;
        }
        throw new IllegalArgumentException(text);
    }

    private static Object parseInstant(String text) {
        String trimmed = text.strip();
        try {
            return OffsetDateTime.parse(trimmed.replace(' ', 'T')).toInstant();
        } catch (DateTimeException e) {
            return LocalDateTime.parse(trimmed, TIMESTAMP_INPUT).toInstant(ZoneOffset.UTC);
        }
    }

    private static Object parseBytes(String text) {
        if (text.startsWith("\\x")) {
            return HexFormat.of().parseHex(text, 2, text.length());
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static Long toLong(BigDecimal value) {
        try {
            return value.setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException e) {
            throw new MimirException(SqlState.NUMERIC_OUT_OF_RANGE, "bigint out of range", e);
        }
    }

    private static Object range(long value, long min, long max, String type) {
        if (value < min || value > max) {
            throw new MimirException(SqlState.NUMERIC_OUT_OF_RANGE, type + " out of range");
        }
        return value;
    }

    private static Object limitLength(Object value, DataType type) {
        String text = (String) value;
        int limit = type.precision();
        if (limit != DataType.UNLIMITED && text.length() > limit && text.codePointCount(0, text.length()) > limit) {
            throw new MimirException(
                    SqlState.STRING_TOO_LONG, "value too long for type character varying(" + limit + ")");
        }
        return text;
    }

    private static Object limitPrecision(Object value, DataType type) {
        BigDecimal decimal = (BigDecimal) value;
        if (type.precision() == DataType.UNLIMITED) {
            return decimal;
        }
        BigDecimal scaled = decimal.setScale(type.scale(), RoundingMode.HALF_UP);
        if (scaled.precision() - scaled.scale() > type.precision() - type.scale()) {
            throw new MimirException(
                    SqlState.NUMERIC_OUT_OF_RANGE,
                    "numeric field overflow: precision " + type.precision() + ", scale " + type.scale());
        }
        return scaled;
    }
}
