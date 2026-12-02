package be.imgn.mimir.exec;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.BinaryOp;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.BinaryOperator;
import java.util.function.IntPredicate;
import java.util.function.LongBinaryOperator;
import org.jspecify.annotations.Nullable;

/** The implementations of SQL operators over runtime values. */
final class Ops {

    private static final int DIVISION_SCALE = 16;
    private static final Map<BinaryOp, BinaryOperator<Object>> LONG_OPS = new EnumMap<>(BinaryOp.class);
    private static final Map<BinaryOp, BinaryOperator<Object>> DOUBLE_OPS = new EnumMap<>(BinaryOp.class);
    private static final Map<BinaryOp, BinaryOperator<Object>> NUMERIC_OPS = new EnumMap<>(BinaryOp.class);
    private static final Map<TypeKind, Map<BinaryOp, BinaryOperator<Object>>> ARITHMETIC =
            new EnumMap<>(TypeKind.class);
    private static final Map<BinaryOp, IntPredicate> COMPARISONS = new EnumMap<>(BinaryOp.class);

    static {
        LONG_OPS.put(BinaryOp.ADD, exact(Math::addExact));
        LONG_OPS.put(BinaryOp.SUB, exact(Math::subtractExact));
        LONG_OPS.put(BinaryOp.MUL, exact(Math::multiplyExact));
        LONG_OPS.put(BinaryOp.DIV, exact((a, b) -> a / nonZero(b)));
        LONG_OPS.put(BinaryOp.MOD, exact((a, b) -> a % nonZero(b)));
        DOUBLE_OPS.put(BinaryOp.ADD, (a, b) -> (Double) a + (Double) b);
        DOUBLE_OPS.put(BinaryOp.SUB, (a, b) -> (Double) a - (Double) b);
        DOUBLE_OPS.put(BinaryOp.MUL, (a, b) -> (Double) a * (Double) b);
        DOUBLE_OPS.put(BinaryOp.DIV, (a, b) -> (Double) a / nonZero((Double) b));
        DOUBLE_OPS.put(BinaryOp.MOD, (a, b) -> (Double) a % nonZero((Double) b));
        NUMERIC_OPS.put(BinaryOp.ADD, (a, b) -> ((BigDecimal) a).add((BigDecimal) b));
        NUMERIC_OPS.put(BinaryOp.SUB, (a, b) -> ((BigDecimal) a).subtract((BigDecimal) b));
        NUMERIC_OPS.put(BinaryOp.MUL, (a, b) -> ((BigDecimal) a).multiply((BigDecimal) b));
        NUMERIC_OPS.put(BinaryOp.DIV, (a, b) -> divide((BigDecimal) a, (BigDecimal) b));
        NUMERIC_OPS.put(BinaryOp.MOD, (a, b) -> ((BigDecimal) a).remainder(nonZero((BigDecimal) b)));
        ARITHMETIC.put(TypeKind.BIGINT, LONG_OPS);
        ARITHMETIC.put(TypeKind.DOUBLE, DOUBLE_OPS);
        ARITHMETIC.put(TypeKind.NUMERIC, NUMERIC_OPS);

        COMPARISONS.put(BinaryOp.EQ, c -> c == 0);
        COMPARISONS.put(BinaryOp.NE, c -> c != 0);
        COMPARISONS.put(BinaryOp.LT, c -> c < 0);
        COMPARISONS.put(BinaryOp.LE, c -> c <= 0);
        COMPARISONS.put(BinaryOp.GT, c -> c > 0);
        COMPARISONS.put(BinaryOp.GE, c -> c >= 0);
    }

    private Ops() {}

    /** The arithmetic operator for a physical numeric kind, or null if there is none. */
    static @Nullable BinaryOperator<Object> arithmetic(TypeKind physical, BinaryOp op) {
        Map<BinaryOp, BinaryOperator<Object>> ops = ARITHMETIC.get(physical);
        return ops == null ? null : ops.get(op);
    }

    /** The test on a comparison result for a comparison operator, or null for other operators. */
    static @Nullable IntPredicate comparison(BinaryOp op) {
        return COMPARISONS.get(op);
    }

    /** Lifts a function of two non-null values to SQL semantics: null if either operand is null. */
    static Eval strict(Eval left, Eval right, BinaryOperator<Object> function) {
        return (row, params) -> {
            Object a = left.eval(row, params);
            if (a == null) {
                return null;
            }
            Object b = right.eval(row, params);
            return b == null ? null : function.apply(a, b);
        };
    }

    static Eval and(Eval left, Eval right) {
        return (row, params) -> {
            Object a = left.eval(row, params);
            if (Boolean.FALSE.equals(a)) {
                return false;
            }
            Object b = right.eval(row, params);
            if (Boolean.FALSE.equals(b)) {
                return false;
            }
            return (a == null || b == null) ? null : Boolean.TRUE;
        };
    }

    static Eval or(Eval left, Eval right) {
        return (row, params) -> {
            Object a = left.eval(row, params);
            if (Boolean.TRUE.equals(a)) {
                return true;
            }
            Object b = right.eval(row, params);
            if (Boolean.TRUE.equals(b)) {
                return true;
            }
            return (a == null || b == null) ? null : Boolean.FALSE;
        };
    }

    static Eval not(Eval operand) {
        return (row, params) -> {
            Object value = operand.eval(row, params);
            return value == null ? null : (Object) !(Boolean) value;
        };
    }

    private static BinaryOperator<Object> exact(LongBinaryOperator operator) {
        return (a, b) -> {
            try {
                return operator.applyAsLong((Long) a, (Long) b);
            } catch (ArithmeticException e) {
                throw new MimirException(SqlState.NUMERIC_OUT_OF_RANGE, "bigint out of range", e);
            }
        };
    }

    private static long nonZero(long divisor) {
        if (divisor == 0) {
            throw divisionByZero();
        }
        return divisor;
    }

    private static double nonZero(double divisor) {
        if (divisor == 0) {
            throw divisionByZero();
        }
        return divisor;
    }

    private static BigDecimal nonZero(BigDecimal divisor) {
        if (divisor.signum() == 0) {
            throw divisionByZero();
        }
        return divisor;
    }

    private static BigDecimal divide(BigDecimal a, BigDecimal b) {
        int scale = Math.max(DIVISION_SCALE, Math.max(a.scale(), b.scale()));
        return a.divide(nonZero(b), scale, RoundingMode.HALF_UP);
    }

    private static MimirException divisionByZero() {
        return new MimirException(SqlState.DIVISION_BY_ZERO, "division by zero");
    }
}
