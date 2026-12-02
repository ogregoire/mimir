package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.type.Casts;
import be.imgn.mimir.type.Values;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** The aggregate functions. */
final class Aggregates {

    private static final int AVG_SCALE = 16;
    private static final DataType NUMERIC = DataType.of(TypeKind.NUMERIC);
    private static final DataType DOUBLE = DataType.of(TypeKind.DOUBLE);
    private static final Map<String, Function<Typed, Spec>> FACTORIES = Map.of(
            "count",
                    arg -> new Spec(
                            () -> new Fold(arg.eval(), 0L, (count, v) -> (Long) count + 1), ExprCompiler.BIGINT),
            "sum", Aggregates::sum,
            "avg", Aggregates::avg,
            "min", arg -> extreme(arg, -1),
            "max", arg -> extreme(arg, 1));

    private Aggregates() {}

    static boolean isAggregate(String name) {
        return FACTORIES.containsKey(name);
    }

    static boolean isAggregate(Expr expr) {
        return expr instanceof Expr.Call call && isAggregate(call.name().toLowerCase(Locale.ROOT));
    }

    /** Builds the aggregate for a call, compiling its argument against the input row. */
    static Spec create(Expr.Call call, ExprCompiler compiler) {
        String name = call.name().toLowerCase(Locale.ROOT);
        if (call.star()) {
            if (!"count".equals(name)) {
                throw new MimirException(SqlState.SYNTAX_ERROR, name + "(*) is not valid");
            }
            return new Spec(
                    () -> new Fold((row, params) -> true, 0L, (count, v) -> (Long) count + 1), ExprCompiler.BIGINT);
        }
        if (call.args().size() != 1) {
            throw new MimirException(SqlState.UNDEFINED_FUNCTION, "aggregate " + name + " takes exactly one argument");
        }
        Typed arg = compiler.compile(call.args().get(0));
        if (arg.type().kind() == TypeKind.UNKNOWN) {
            arg = ExprCompiler.coerce(arg, ExprCompiler.TEXT);
        }
        Spec spec = Objects.requireNonNull(FACTORIES.get(name)).apply(arg);
        if (!call.distinct()) {
            return spec;
        }
        Supplier<Accumulator> plain = spec.factory();
        Eval value = arg.eval();
        return new Spec(() -> new Distinct(plain.get(), value), spec.type());
    }

    private static Spec sum(Typed arg) {
        TypeKind physical = requireNumeric("sum", arg);
        if (physical == TypeKind.BIGINT) {
            return new Spec(
                    () -> new Fold(arg.eval(), null, (a, b) -> Math.addExact((Long) a, (Long) b)), ExprCompiler.BIGINT);
        }
        if (physical == TypeKind.DOUBLE) {
            return new Spec(() -> new Fold(arg.eval(), null, (a, b) -> (Double) a + (Double) b), DOUBLE);
        }
        return new Spec(() -> new Fold(arg.eval(), null, (a, b) -> ((BigDecimal) a).add((BigDecimal) b)), NUMERIC);
    }

    private static Spec avg(Typed arg) {
        TypeKind physical = requireNumeric("avg", arg);
        DataType type = physical == TypeKind.DOUBLE ? DOUBLE : NUMERIC;
        Eval value = ExprCompiler.coerce(arg, type).eval();
        return new Spec(() -> new Average(value), type);
    }

    private static Spec extreme(Typed arg, int sign) {
        BinaryOperator<Object> pick = (best, v) -> Values.compare(v, best) * sign > 0 ? v : best;
        return new Spec(() -> new Fold(arg.eval(), null, pick), arg.type());
    }

    private static TypeKind requireNumeric(String name, Typed arg) {
        if (!ExprCompiler.isNumeric(arg.type().kind())) {
            throw new MimirException(
                    SqlState.UNDEFINED_FUNCTION,
                    "function " + name + "(" + arg.type().kind().name().toLowerCase(Locale.ROOT) + ") does not exist");
        }
        return Casts.physical(arg.type().kind());
    }

    /** The running state of one aggregate for one group. */
    interface Accumulator {
        void add(Object[] row, Object[] params);

        @Nullable
        Object result();
    }

    /** An aggregate ready to be instantiated per group, with its result type. */
    record Spec(Supplier<Accumulator> factory, DataType type) {}

    /** Combines the non-null inputs with a binary function; the first input seeds a null state. */
    private static final class Fold implements Accumulator {
        private final Eval input;
        private final BinaryOperator<Object> combine;
        private final boolean counting;
        private @Nullable Object state;

        Fold(Eval input, @Nullable Object initial, BinaryOperator<Object> combine) {
            this.input = input;
            this.state = initial;
            this.combine = combine;
            this.counting = initial != null;
        }

        @Override
        public void add(Object[] row, Object[] params) {
            accept(input.eval(row, params));
        }

        void accept(@Nullable Object value) {
            if (value != null) {
                state = state == null && !counting ? value : combine.apply(Objects.requireNonNull(state), value);
            }
        }

        @Override
        public @Nullable Object result() {
            return state;
        }
    }

    private static final class Average implements Accumulator {
        private final Eval input;
        private @Nullable Object sum;
        private long count;

        Average(Eval input) {
            this.input = input;
        }

        @Override
        public void add(Object[] row, Object[] params) {
            Object value = input.eval(row, params);
            if (value == null) {
                return;
            }
            count++;
            if (sum == null) {
                sum = value;
            } else if (value instanceof Double d) {
                sum = (Double) sum + d;
            } else {
                sum = ((BigDecimal) sum).add((BigDecimal) value);
            }
        }

        @Override
        public @Nullable Object result() {
            if (sum == null) {
                return null;
            }
            if (sum instanceof Double d) {
                return d / count;
            }
            return ((BigDecimal) sum).divide(BigDecimal.valueOf(count), AVG_SCALE, RoundingMode.HALF_UP);
        }
    }

    /** Feeds each distinct non-null value once to another accumulator. */
    private static final class Distinct implements Accumulator {
        private final Accumulator target;
        private final Eval value;
        private final Set<GroupKey> seen = new HashSet<>();

        Distinct(Accumulator target, Eval value) {
            this.target = target;
            this.value = value;
        }

        @Override
        public void add(Object[] row, Object[] params) {
            Object v = value.eval(row, params);
            if (v != null && seen.add(new GroupKey(new Object[] {v}))) {
                target.add(row, params);
            }
        }

        @Override
        public @Nullable Object result() {
            return target.result();
        }
    }
}
