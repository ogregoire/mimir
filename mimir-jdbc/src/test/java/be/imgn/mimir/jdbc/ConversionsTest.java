package be.imgn.mimir.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.TypeKind;
import java.math.BigDecimal;
import java.math.BigInteger;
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
import java.time.temporal.ChronoUnit;
import java.util.GregorianCalendar;
import java.util.Objects;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConversionsTest {

    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final LocalDateTime NOON = LocalDateTime.of(2026, 12, 2, 12, 0, 0, 123_456_000);

    private static OffsetDateTime sent(Object parameter) {
        return (OffsetDateTime) Objects.requireNonNull(Conversions.parameter(parameter));
    }

    @Test
    void numbersNarrowWithinRangeAndCutFractions() throws SQLException {
        assertThat(Conversions.toLong(42L, Integer.MIN_VALUE, Integer.MAX_VALUE, "int"))
                .isEqualTo(42);
        assertThat(Conversions.toLong(new BigDecimal("7.9"), 0, 10, "int")).isEqualTo(7);
        assertThat(Conversions.toLong(-7.9, -10, 10, "int")).isEqualTo(-7);
        assertThat(Conversions.toLong(" 12 ", 0, 100, "int")).isEqualTo(12);
        assertThat(Conversions.toLong(true, 0, 1, "int")).isEqualTo(1);
        assertThatThrownBy(() -> Conversions.toLong(1L << 40, Integer.MIN_VALUE, Integer.MAX_VALUE, "int"))
                .isInstanceOf(SQLException.class)
                .hasFieldOrPropertyWithValue("SQLState", "22003");
        assertThatThrownBy(() -> Conversions.toLong(1e30, Long.MIN_VALUE, Long.MAX_VALUE, "long"))
                .hasFieldOrPropertyWithValue("SQLState", "22003");
        assertThatThrownBy(() -> Conversions.toLong("abc", 0, 1, "int"))
                .hasFieldOrPropertyWithValue("SQLState", "22P02");
        assertThatThrownBy(() -> Conversions.toLong(LocalDate.EPOCH, 0, 1, "int"))
                .hasFieldOrPropertyWithValue("SQLState", "22P02");
        assertThat(Conversions.toDouble(3L)).isEqualTo(3.0);
        assertThat(Conversions.toDouble("2.5")).isEqualTo(2.5);
        assertThat(Conversions.toBigDecimal(0.1)).isEqualTo(new BigDecimal("0.1"));
        assertThat(Conversions.toBigDecimal("1.50")).isEqualTo(new BigDecimal("1.50"));
        assertThat(Conversions.toBoolean(0L)).isFalse();
        assertThat(Conversions.toBoolean(new BigDecimal("0.5"))).isTrue();
        assertThat(Conversions.toBoolean(" T ")).isTrue();
        assertThat(Conversions.toBoolean("off")).isFalse();
        assertThatThrownBy(() -> Conversions.toBoolean("maybe")).isInstanceOf(SQLException.class);
    }

    @Test
    void textFollowsTheDeclaredType() {
        assertThat(Conversions.text(0.1f + 0.0, TypeKind.REAL)).isEqualTo("0.1");
        assertThat(Conversions.text(0.1, TypeKind.DOUBLE)).isEqualTo("0.1");
        assertThat(Conversions.text(new BigDecimal("1E+3"), TypeKind.NUMERIC)).isEqualTo("1000");
        assertThat(Conversions.text(new byte[] {1, (byte) 0xab}, TypeKind.BYTEA))
                .isEqualTo("\\x01ab");
        assertThat(Conversions.text(LocalTime.of(10, 15), TypeKind.TIME)).isEqualTo("10:15:00");
        assertThat(Conversions.text(NOON, TypeKind.TIMESTAMP)).isEqualTo("2026-12-02 12:00:00.123456");
        assertThat(Conversions.text(NOON.withNano(0).toInstant(ZoneOffset.UTC), TypeKind.TIMESTAMPTZ))
                .isEqualTo("2026-12-02 12:00:00+00");
        assertThat(Conversions.text(LocalDate.of(2026, 1, 2), TypeKind.DATE)).isEqualTo("2026-01-02");
        assertThat(Conversions.text(true, TypeKind.BOOLEAN)).isEqualTo("true");
    }

    @Test
    void datesAndTimesAreReadInAZone() throws SQLException {
        Instant instant = NOON.toInstant(ZoneOffset.UTC);
        assertThat(Conversions.toLocalDateTime(instant, TOKYO)).isEqualTo(NOON.plusHours(9));
        assertThat(Conversions.toInstant(NOON, TOKYO)).isEqualTo(instant.minusSeconds(9 * 3600));
        assertThat(Conversions.toInstant(OffsetDateTime.of(NOON, ZoneOffset.ofHours(2)), TOKYO))
                .isEqualTo(instant.minusSeconds(2 * 3600));
        assertThat(Conversions.toLocalDate(instant.plusSeconds(4 * 3600), TOKYO))
                .isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(Conversions.toLocalDate("2026-02-03", TOKYO)).isEqualTo(LocalDate.of(2026, 2, 3));
        assertThat(Conversions.toLocalTime(NOON, TOKYO)).isEqualTo(NOON.toLocalTime());
        assertThat(Conversions.toLocalDateTime("2026-12-02 12:00:00.123456", TOKYO))
                .isEqualTo(NOON);
        assertThat(Conversions.toLocalDateTime(LocalDate.of(2026, 12, 2), TOKYO))
                .isEqualTo(LocalDate.of(2026, 12, 2).atStartOfDay());
        assertThat(Conversions.toTimestamp(NOON, TOKYO).toInstant())
                .isEqualTo(NOON.atZone(TOKYO).toInstant());
        assertThat(Conversions.toTimestamp(instant, TOKYO).toInstant()).isEqualTo(instant);
        ZoneId here = ZoneId.systemDefault();
        assertThat(Conversions.toTimestamp(NOON, here)).isEqualTo(Timestamp.valueOf(NOON));
        assertThat(Conversions.toDate(LocalDate.of(2026, 12, 2), here)).isEqualTo(Date.valueOf("2026-12-02"));
        assertThat(Conversions.toTime(LocalTime.of(10, 15, 30), here)).isEqualTo(Time.valueOf("10:15:30"));
        assertThatThrownBy(() -> Conversions.toLocalDate("yesterday", here))
                .hasFieldOrPropertyWithValue("SQLState", "22P02");
        assertThatThrownBy(() -> Conversions.toLocalTime(5L, here)).isInstanceOf(SQLException.class);
    }

    @Test
    void objectsHaveTheClassJdbcPrescribes() throws SQLException {
        assertThat(Conversions.object(5L, TypeKind.INTEGER)).isEqualTo(5);
        assertThat(Conversions.object(5L, TypeKind.SMALLINT)).isEqualTo(5);
        assertThat(Conversions.object(5L, TypeKind.BIGINT)).isEqualTo(5L);
        assertThat(Conversions.object(5L, TypeKind.TEXT)).isEqualTo(5L);
        assertThat(Conversions.object(1.5, TypeKind.REAL)).isEqualTo(1.5f);
        assertThat(Conversions.object(1.5, TypeKind.DOUBLE)).isEqualTo(1.5);
        assertThat(Conversions.object(LocalDate.of(2026, 12, 2), TypeKind.DATE)).isEqualTo(Date.valueOf("2026-12-02"));
        assertThat(Conversions.object(NOON, TypeKind.TIMESTAMP)).isEqualTo(Timestamp.valueOf(NOON));
        assertThat(Conversions.object(NOON.toInstant(ZoneOffset.UTC), TypeKind.TIMESTAMPTZ))
                .isEqualTo(NOON.atOffset(ZoneOffset.UTC));
        UUID uuid = UUID.randomUUID();
        assertThat(Conversions.object(uuid, TypeKind.UUID)).isSameAs(uuid);

        assertThat(Conversions.object(5L, Integer.class, TypeKind.BIGINT)).isEqualTo(5);
        assertThat(Conversions.object(5L, Short.class, TypeKind.BIGINT)).isEqualTo((short) 5);
        assertThat(Conversions.object(5L, BigInteger.class, TypeKind.BIGINT)).isEqualTo(BigInteger.valueOf(5));
        assertThat(Conversions.object(5L, String.class, TypeKind.BIGINT)).isEqualTo("5");
        assertThat(Conversions.object(5L, Object.class, TypeKind.INTEGER)).isEqualTo(5);
        assertThat(Conversions.object(NOON, LocalDate.class, TypeKind.TIMESTAMP))
                .isEqualTo(NOON.toLocalDate());
        assertThat(Conversions.object(NOON.toInstant(ZoneOffset.UTC), Instant.class, TypeKind.TIMESTAMPTZ))
                .isEqualTo(NOON.toInstant(ZoneOffset.UTC));
        assertThat(Conversions.object(NOON.toInstant(ZoneOffset.UTC), ZonedDateTime.class, TypeKind.TIMESTAMPTZ)
                        .toInstant())
                .isEqualTo(NOON.toInstant(ZoneOffset.UTC));
        assertThat(Conversions.object(uuid.toString(), UUID.class, TypeKind.TEXT))
                .isEqualTo(uuid);
        assertThatThrownBy(() -> Conversions.object(5L, Thread.class, TypeKind.BIGINT))
                .hasFieldOrPropertyWithValue("SQLState", "0A000");
    }

    @Test
    void parametersBecomeWhatTheEngineAccepts() {
        assertThat(Conversions.parameter(null)).isNull();
        assertThat(Conversions.parameter(7)).isEqualTo(7);
        assertThat(Conversions.parameter('x')).isEqualTo("x");
        assertThat(Conversions.parameter(TypeKind.DATE)).isEqualTo("DATE");
        assertThat(Conversions.parameter(Date.valueOf("2026-12-02"))).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(Conversions.parameter(Time.valueOf("10:15:30"))).isEqualTo(LocalTime.of(10, 15, 30));
        Timestamp timestamp = Timestamp.valueOf(NOON);
        OffsetDateTime sent = sent(timestamp);
        assertThat(sent.toLocalDateTime()).isEqualTo(NOON);
        assertThat(sent.toInstant()).isEqualTo(timestamp.toInstant());
        Object legacy = GregorianCalendar.from(timestamp.toInstant().atZone(ZoneOffset.UTC))
                .getTime();
        assertThat(sent(legacy).toInstant()).isEqualTo(timestamp.toInstant().truncatedTo(ChronoUnit.MILLIS));
        GregorianCalendar calendar = new GregorianCalendar(TimeZone.getTimeZone(TOKYO));
        calendar.setTimeInMillis(timestamp.getTime());
        OffsetDateTime inTokyo = sent(calendar);
        assertThat(inTokyo.getOffset()).isEqualTo(ZoneOffset.ofHours(9));
        ZonedDateTime zoned = NOON.atZone(TOKYO);
        assertThat(Conversions.parameter(zoned)).isEqualTo(zoned.toOffsetDateTime());
        assertThat(Conversions.parameter(NOON)).isSameAs(NOON);
    }
}
