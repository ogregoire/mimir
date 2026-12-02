package be.imgn.mimir.jdbc;

import be.imgn.mimir.DataType;
import be.imgn.mimir.TypeKind;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * How each engine type appears through JDBC.
 *
 * @param jdbcType the {@link Types} constant
 * @param name the SQL name of the type
 * @param javaClass the class {@code getObject} returns for it
 * @param precision the precision reported when a column declares none
 * @param displaySize the number of characters a value normally needs
 * @param signed whether values can be negative
 */
record TypeInfo(int jdbcType, String name, Class<?> javaClass, int precision, int displaySize, boolean signed) {

    private static final int UNBOUNDED = Integer.MAX_VALUE;
    private static final int SMALLINT_DIGITS = 5;
    private static final int INTEGER_DIGITS = 10;
    private static final int BIGINT_DIGITS = 19;
    private static final int REAL_DIGITS = 8;
    private static final int DOUBLE_DIGITS = 17;
    private static final int NUMERIC_DIGITS = 1000;
    private static final int DATE_LENGTH = 10;
    private static final int TIME_LENGTH = 15;
    private static final int TIMESTAMP_LENGTH = 26;
    private static final int TIMESTAMPTZ_LENGTH = 32;
    private static final int UUID_LENGTH = 36;
    private static final int FLOAT_LENGTH = 15;
    private static final int DOUBLE_LENGTH = 25;
    private static final Map<TypeKind, TypeInfo> BY_KIND = new EnumMap<>(TypeKind.class);

    static {
        BY_KIND.put(TypeKind.UNKNOWN, new TypeInfo(Types.VARCHAR, "text", String.class, UNBOUNDED, UNBOUNDED, false));
        BY_KIND.put(TypeKind.BOOLEAN, new TypeInfo(Types.BOOLEAN, "boolean", Boolean.class, 1, 1 + 2 + 2, false));
        BY_KIND.put(
                TypeKind.SMALLINT,
                new TypeInfo(Types.SMALLINT, "smallint", Integer.class, SMALLINT_DIGITS, SMALLINT_DIGITS + 1, true));
        BY_KIND.put(
                TypeKind.INTEGER,
                new TypeInfo(Types.INTEGER, "integer", Integer.class, INTEGER_DIGITS, INTEGER_DIGITS + 1, true));
        BY_KIND.put(
                TypeKind.BIGINT,
                new TypeInfo(Types.BIGINT, "bigint", Long.class, BIGINT_DIGITS, BIGINT_DIGITS + 1, true));
        BY_KIND.put(TypeKind.REAL, new TypeInfo(Types.REAL, "real", Float.class, REAL_DIGITS, FLOAT_LENGTH, true));
        BY_KIND.put(
                TypeKind.DOUBLE,
                new TypeInfo(Types.DOUBLE, "double precision", Double.class, DOUBLE_DIGITS, DOUBLE_LENGTH, true));
        BY_KIND.put(
                TypeKind.NUMERIC,
                new TypeInfo(Types.NUMERIC, "numeric", BigDecimal.class, NUMERIC_DIGITS, NUMERIC_DIGITS + 2, true));
        BY_KIND.put(TypeKind.TEXT, new TypeInfo(Types.VARCHAR, "text", String.class, UNBOUNDED, UNBOUNDED, false));
        BY_KIND.put(TypeKind.BYTEA, new TypeInfo(Types.VARBINARY, "bytea", byte[].class, UNBOUNDED, UNBOUNDED, false));
        BY_KIND.put(TypeKind.DATE, new TypeInfo(Types.DATE, "date", Date.class, DATE_LENGTH, DATE_LENGTH, false));
        BY_KIND.put(TypeKind.TIME, new TypeInfo(Types.TIME, "time", Time.class, TIME_LENGTH, TIME_LENGTH, false));
        BY_KIND.put(
                TypeKind.TIMESTAMP,
                new TypeInfo(Types.TIMESTAMP, "timestamp", Timestamp.class, TIMESTAMP_LENGTH, TIMESTAMP_LENGTH, false));
        BY_KIND.put(
                TypeKind.TIMESTAMPTZ,
                new TypeInfo(
                        Types.TIMESTAMP_WITH_TIMEZONE,
                        "timestamptz",
                        OffsetDateTime.class,
                        TIMESTAMPTZ_LENGTH,
                        TIMESTAMPTZ_LENGTH,
                        false));
        BY_KIND.put(TypeKind.UUID, new TypeInfo(Types.OTHER, "uuid", UUID.class, UUID_LENGTH, UUID_LENGTH, false));
    }

    /** Returns the description of a type family. */
    static TypeInfo of(TypeKind kind) {
        return Objects.requireNonNull(BY_KIND.get(kind));
    }

    /** The SQL name of a column type; text with a length limit is {@code varchar}. */
    static String name(DataType type) {
        boolean limited = type.kind() == TypeKind.TEXT && type.precision() != DataType.UNLIMITED;
        return limited ? "varchar" : of(type.kind()).name();
    }

    /** The precision of a column type: the declared one, else the default of its family. */
    static int precision(DataType type) {
        return type.precision() != DataType.UNLIMITED
                ? type.precision()
                : of(type.kind()).precision();
    }

    /** The scale of a column type: digits after the decimal point, zero where that means nothing. */
    static int scale(DataType type) {
        return type.kind() == TypeKind.NUMERIC && type.precision() != DataType.UNLIMITED ? type.scale() : 0;
    }

    /** The number of characters a value of a column type normally needs. */
    static int displaySize(DataType type) {
        boolean declared = type.precision() != DataType.UNLIMITED;
        if (declared && type.kind() == TypeKind.NUMERIC) {
            return type.precision() + 2;
        }
        return declared && type.kind() == TypeKind.TEXT
                ? type.precision()
                : of(type.kind()).displaySize();
    }
}
