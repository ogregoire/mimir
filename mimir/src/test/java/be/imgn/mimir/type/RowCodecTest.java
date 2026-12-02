package be.imgn.mimir.type;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.TypeKind;
import java.lang.foreign.MemorySegment;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class RowCodecTest {

    @Test
    void everyTypeRoundTripsWithNullsAndHeader() {
        TypeKind[] kinds = {
            TypeKind.BOOLEAN, TypeKind.SMALLINT, TypeKind.INTEGER, TypeKind.BIGINT, TypeKind.REAL,
            TypeKind.DOUBLE, TypeKind.NUMERIC, TypeKind.TEXT, TypeKind.BYTEA, TypeKind.DATE,
            TypeKind.TIME, TypeKind.TIMESTAMP, TypeKind.TIMESTAMPTZ, TypeKind.UUID, TypeKind.TEXT
        };
        DataType[] types = Arrays.stream(kinds).map(DataType::of).toArray(DataType[]::new);
        Object[] row = {
            true,
            -7L,
            123_456L,
            Long.MIN_VALUE,
            1.5,
            Math.PI,
            new BigDecimal("-12345678901234567890.0010"),
            "héllo " + "x".repeat(1000),
            new byte[] {0, 1, -1},
            LocalDate.of(2026, 12, 1),
            LocalTime.of(23, 59, 59, 123_000),
            LocalDateTime.of(1969, 7, 20, 20, 17, 40, 1000),
            Instant.parse("2026-12-01T10:15:30.123456Z"),
            UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
            null
        };

        byte[] encoded = RowCodec.encode(row, types, 16);
        Object[] decoded = RowCodec.decode(MemorySegment.ofArray(encoded), 16, encoded.length - 16, types);

        assertThat(decoded).usingRecursiveFieldByFieldElementComparator().containsExactly(row);
        assertThat(Arrays.copyOf(encoded, 16)).containsOnly(0);
    }

    @Test
    void castsConvertAndEnforceConstraints() {
        assertThat(Casts.cast("42", DataType.of(TypeKind.INTEGER))).isEqualTo(42L);
        assertThat(Casts.cast(2.5, DataType.of(TypeKind.BIGINT))).isEqualTo(3L);
        assertThat(Casts.cast(7L, DataType.of(TypeKind.TEXT))).isEqualTo("7");
        assertThat(Casts.cast(new BigDecimal("1.005"), new DataType(TypeKind.NUMERIC, 5, 2)))
                .isEqualTo(new BigDecimal("1.01"));
        assertThat(Casts.cast("2026-12-01 10:00", DataType.of(TypeKind.TIMESTAMP)))
                .isEqualTo(LocalDateTime.of(2026, 12, 1, 10, 0));
        assertThat(Casts.cast(LocalDateTime.of(2026, 12, 1, 10, 0), DataType.of(TypeKind.TEXT)))
                .isEqualTo("2026-12-01 10:00:00");
        assertThat(Casts.cast("yes", DataType.of(TypeKind.BOOLEAN))).isEqualTo(true);

        assertSqlState(() -> Casts.cast(40_000L, DataType.of(TypeKind.SMALLINT)), "22003");
        assertSqlState(() -> Casts.cast("abcdef", new DataType(TypeKind.TEXT, 3, 0)), "22001");
        assertSqlState(() -> Casts.cast("12x", DataType.of(TypeKind.INTEGER)), "22P02");
        assertSqlState(() -> Casts.cast(new BigDecimal("1000"), new DataType(TypeKind.NUMERIC, 5, 2)), "22003");
        assertSqlState(() -> Casts.cast(true, DataType.of(TypeKind.DATE)), "42846");
        assertThat(Casts.exists(TypeKind.INTEGER, TypeKind.TEXT)).isTrue();
        assertThat(Casts.exists(TypeKind.BOOLEAN, TypeKind.DATE)).isFalse();
    }

    private static void assertSqlState(ThrowingCallable call, String state) {
        assertThatThrownBy(call).isInstanceOf(MimirException.class).hasFieldOrPropertyWithValue("sqlState", state);
    }
}
