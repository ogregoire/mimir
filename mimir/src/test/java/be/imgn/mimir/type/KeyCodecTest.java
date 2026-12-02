package be.imgn.mimir.type;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.mimir.DataType;
import be.imgn.mimir.TypeKind;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class KeyCodecTest {

    @Test
    void encodedOrderMatchesValueOrder() {
        assertOrdered(TypeKind.BIGINT, Long.MIN_VALUE, -5L, -1L, 0L, 1L, 300L, Long.MAX_VALUE, null);
        assertOrdered(TypeKind.DOUBLE, Double.NEGATIVE_INFINITY, -2.5, -0.0, 1e-9, 2.5, 1e300, null);
        assertOrdered(TypeKind.TEXT, "", "a", "a\0", "a\0b", "ab", "b", "é", null);
        assertOrdered(TypeKind.BOOLEAN, false, true, null);
        assertOrdered(TypeKind.DATE, LocalDate.of(1969, 12, 31), LocalDate.of(1970, 1, 1), LocalDate.of(2026, 1, 1));
        assertOrdered(
                TypeKind.NUMERIC,
                new BigDecimal("-1000.5"),
                new BigDecimal("-12"),
                new BigDecimal("-1.51"),
                new BigDecimal("-1.5"),
                new BigDecimal("-0.001"),
                BigDecimal.ZERO,
                new BigDecimal("0.0005"),
                new BigDecimal("0.49"),
                new BigDecimal("0.5"),
                new BigDecimal("0.51"),
                new BigDecimal("9"),
                new BigDecimal("10"),
                new BigDecimal("123456789012345678901234567890"));
    }

    @Test
    void equalNumericsEncodeEquallyWhateverTheirScale() {
        DataType[] types = {DataType.of(TypeKind.NUMERIC)};
        assertThat(KeyCodec.encode(new Object[] {new BigDecimal("1.50")}, 1, types, new boolean[1]))
                .isEqualTo(KeyCodec.encode(new Object[] {new BigDecimal("1.5")}, 1, types, new boolean[1]));
    }

    @Test
    void descendingColumnsReverseTheOrderAndCompositeKeysCompareColumnWise() {
        DataType[] types = {DataType.of(TypeKind.TEXT), DataType.of(TypeKind.INTEGER)};
        boolean[] descending = {false, true};
        List<byte[]> keys = new ArrayList<>();
        keys.add(KeyCodec.encode(new Object[] {"a", 2L}, 2, types, descending));
        keys.add(KeyCodec.encode(new Object[] {"a", 1L}, 2, types, descending));
        keys.add(KeyCodec.encode(new Object[] {"ab", 9L}, 2, types, descending));
        keys.add(KeyCodec.encode(new Object[] {"b", null}, 2, types, descending));
        keys.add(KeyCodec.encode(new Object[] {"b", 5L}, 2, types, descending));
        List<byte[]> sorted = new ArrayList<>(keys);
        sorted.sort(Arrays::compareUnsigned);
        assertThat(sorted).containsExactlyElementsOf(keys);
        assertThat(KeyCodec.encode(new Object[] {"a", 2L}, 1, types, descending))
                .isEqualTo(Arrays.copyOf(keys.get(0), 4));
    }

    private static void assertOrdered(TypeKind kind, @Nullable Object... ascending) {
        DataType[] types = {DataType.of(kind)};
        List<byte[]> keys = new ArrayList<>();
        for (Object value : ascending) {
            keys.add(KeyCodec.encode(new Object[] {value}, 1, types, new boolean[1]));
        }
        Comparator<byte[]> order = Arrays::compareUnsigned;
        for (int i = 1; i < keys.size(); i++) {
            assertThat(order.compare(keys.get(i - 1), keys.get(i)))
                    .as(ascending[i - 1] + " < " + ascending[i])
                    .isNegative();
        }
    }
}
