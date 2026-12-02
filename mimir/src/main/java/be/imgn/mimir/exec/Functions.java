package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.type.Casts;
import be.imgn.mimir.type.Values;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/** The built-in scalar functions. */
final class Functions {

    private static final DataType NUMERIC = DataType.of(TypeKind.NUMERIC);
    private static final DataType DOUBLE = DataType.of(TypeKind.DOUBLE);
    private static final Map<String, Function<List<Typed>, Typed>> FUNCTIONS = new HashMap<>();

    static {
        FUNCTIONS.put("coalesce", Functions::coalesce);
        FUNCTIONS.put("nullif", Functions::nullif);
        FUNCTIONS.put("greatest", args -> extreme(args, 1));
        FUNCTIONS.put("least", args -> extreme(args, -1));
        FUNCTIONS.put("now", Functions::now);
        text("lower", v -> ((String) v).toLowerCase(Locale.ROOT), ExprCompiler.TEXT);
        text("upper", v -> ((String) v).toUpperCase(Locale.ROOT), ExprCompiler.TEXT);
        text("trim", v -> ((String) v).strip(), ExprCompiler.TEXT);
        text("ltrim", v -> ((String) v).stripLeading(), ExprCompiler.TEXT);
        text("rtrim", v -> ((String) v).stripTrailing(), ExprCompiler.TEXT);
        text("length", v -> (long) ((String) v).codePointCount(0, ((String) v).length()), ExprCompiler.INTEGER);
        FUNCTIONS.put("char_length", FUNCTIONS.get("length"));
        FUNCTIONS.put("abs", Functions::abs);
        FUNCTIONS.put("round", Functions::round);
        FUNCTIONS.put("floor", args -> rounding("floor", args, RoundingMode.FLOOR));
        FUNCTIONS.put("ceil", args -> rounding("ceil", args, RoundingMode.CEILING));
        FUNCTIONS.put("ceiling", FUNCTIONS.get("ceil"));
        FUNCTIONS.put("sqrt", args -> strict("sqrt", args, List.of(DOUBLE), DOUBLE, v -> Math.sqrt((Double) v[0])));
        FUNCTIONS.put("substr", Functions::substr);
        FUNCTIONS.put("substring", Functions::substr);
        FUNCTIONS.put(
                "replace",
                args -> strict(
                        "replace",
                        args,
                        List.of(ExprCompiler.TEXT, ExprCompiler.TEXT, ExprCompiler.TEXT),
                        ExprCompiler.TEXT,
                        v -> ((String) v[0]).replace((String) v[1], (String) v[2])));
    }

    private Functions() {}

    static Typed compile(String name, List<Typed> args) {
        Function<List<Typed>, Typed> function = FUNCTIONS.get(name);
        if (function == null) {
            throw undefined(name, args);
        }
        return function.apply(args);
    }

    private static MimirException undefined(String name, List<Typed> args) {
        StringBuilder signature = new StringBuilder(name).append('(');
        for (int i = 0; i < args.size(); i++) {
            signature
                    .append(i == 0 ? "" : ", ")
                    .append(args.get(i).type().kind().name().toLowerCase(Locale.ROOT));
        }
        return new MimirException(SqlState.UNDEFINED_FUNCTION, "function " + signature.append(')') + " does not exist");
    }

    private static void text(String name, UnaryOperator<Object> function, DataType result) {
        FUNCTIONS.put(name, args -> strict(name, args, List.of(ExprCompiler.TEXT), result, v -> function.apply(v[0])));
    }

    /** A function of fixed argument types that returns null when any argument is null. */
    private static Typed strict(
            String name, List<Typed> args, List<DataType> types, DataType result, Function<Object[], Object> function) {
        if (args.size() != types.size()) {
            throw undefined(name, args);
        }
        Eval[] evals = new Eval[args.size()];
        boolean constant = true;
        for (int i = 0; i < evals.length; i++) {
            evals[i] = ExprCompiler.coerce(args.get(i), types.get(i)).eval();
            constant &= args.get(i).constant();
        }
        Eval eval = (row, params) -> {
            Object[] values = new Object[evals.length];
            for (int i = 0; i < evals.length; i++) {
                values[i] = evals[i].eval(row, params);
                if (values[i] == null) {
                    return null;
                }
            }
            return function.apply(values);
        };
        return new Typed(eval, result, constant).folded();
    }

    private static DataType commonType(String name, List<Typed> args) {
        if (args.isEmpty()) {
            throw undefined(name, args);
        }
        DataType type = ExprCompiler.UNKNOWN;
        for (Typed arg : args) {
            type = ExprCompiler.commonResult(type, arg.type());
        }
        return type.kind() == TypeKind.UNKNOWN ? ExprCompiler.TEXT : type;
    }

    private static Eval[] coerceAll(List<Typed> args, DataType type) {
        Eval[] evals = new Eval[args.size()];
        for (int i = 0; i < evals.length; i++) {
            evals[i] = ExprCompiler.coerce(args.get(i), type).eval();
        }
        return evals;
    }

    private static Typed coalesce(List<Typed> args) {
        DataType type = commonType("coalesce", args);
        Eval[] evals = coerceAll(args, type);
        return new Typed((row, params) -> firstNonNull(evals, row, params), type, false);
    }

    private static @Nullable Object firstNonNull(Eval[] evals, Object[] row, Object[] params) {
        for (Eval eval : evals) {
            Object value = eval.eval(row, params);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Typed nullif(List<Typed> args) {
        if (args.size() != 2) {
            throw undefined("nullif", args);
        }
        DataType type = commonType("nullif", args);
        Eval[] evals = coerceAll(args, type);
        return new Typed(
                (row, params) -> {
                    Object a = evals[0].eval(row, params);
                    Object b = evals[1].eval(row, params);
                    return a != null && b != null && Values.equal(a, b) ? null : a;
                },
                type,
                false);
    }

    /** {@code GREATEST} (sign 1) and {@code LEAST} (sign -1): nulls are ignored. */
    private static Typed extreme(List<Typed> args, int sign) {
        DataType type = commonType(sign > 0 ? "greatest" : "least", args);
        Eval[] evals = coerceAll(args, type);
        BinaryOperator<@Nullable Object> pick = (best, value) ->
                best == null || (value != null && Values.compare(value, best) * sign > 0) ? value : best;
        return new Typed(
                (row, params) -> {
                    Object best = null;
                    for (Eval eval : evals) {
                        Object value = eval.eval(row, params);
                        best = value == null ? best : pick.apply(best, value);
                    }
                    return best;
                },
                type,
                false);
    }

    private static Typed now(List<Typed> args) {
        if (!args.isEmpty()) {
            throw undefined("now", args);
        }
        return new Typed(
                (row, params) -> Instant.now().truncatedTo(ChronoUnit.MICROS),
                DataType.of(TypeKind.TIMESTAMPTZ),
                false);
    }

    private static DataType numericArgument(String name, List<Typed> args) {
        if (args.isEmpty() || !ExprCompiler.isNumeric(args.get(0).type().kind())) {
            throw undefined(name, args);
        }
        return DataType.of(args.get(0).type().kind());
    }

    private static Typed abs(List<Typed> args) {
        DataType type = numericArgument("abs", args);
        TypeKind physical = Casts.physical(type.kind());
        UnaryOperator<Object> function;
        if (physical == TypeKind.BIGINT) {
            function = v -> Math.absExact((Long) v);
        } else if (physical == TypeKind.DOUBLE) {
            function = v -> Math.abs((Double) v);
        } else {
            function = v -> ((BigDecimal) v).abs();
        }
        return strict("abs", args, List.of(type), type, v -> function.apply(v[0]));
    }

    private static Typed round(List<Typed> args) {
        DataType type = numericArgument("round", args);
        if (args.size() == 2) {
            return strict(
                    "round",
                    args,
                    List.of(NUMERIC, ExprCompiler.INTEGER),
                    NUMERIC,
                    v -> ((BigDecimal) v[0]).setScale(((Long) v[1]).intValue(), RoundingMode.HALF_UP));
        }
        return rounding("round", args, type.kind() == TypeKind.DOUBLE ? RoundingMode.HALF_EVEN : RoundingMode.HALF_UP);
    }

    /** Rounds to an integral value, keeping floating point floating and everything else numeric. */
    private static Typed rounding(String name, List<Typed> args, RoundingMode mode) {
        DataType type = numericArgument(name, args);
        if (Casts.physical(type.kind()) == TypeKind.DOUBLE) {
            return strict(
                    name,
                    args,
                    List.of(DOUBLE),
                    DOUBLE,
                    v -> BigDecimal.valueOf((Double) v[0]).setScale(0, mode).doubleValue());
        }
        return strict(name, args, List.of(NUMERIC), NUMERIC, v -> ((BigDecimal) v[0]).setScale(0, mode));
    }

    private static Typed substr(List<Typed> args) {
        if (args.size() == 2) {
            return strict(
                    "substr",
                    args,
                    List.of(ExprCompiler.TEXT, ExprCompiler.INTEGER),
                    ExprCompiler.TEXT,
                    v -> substring((String) v[0], (Long) v[1], Integer.MAX_VALUE));
        }
        return strict(
                "substr",
                args,
                List.of(ExprCompiler.TEXT, ExprCompiler.INTEGER, ExprCompiler.INTEGER),
                ExprCompiler.TEXT,
                v -> substring((String) v[0], (Long) v[1], (Long) v[2]));
    }

    /** SQL substring: positions start at one, and a start before the string shortens the result. */
    private static String substring(String text, long from, long length) {
        long start = Math.max(from, 1) - 1;
        long end = Math.min(from - 1 + Math.max(length, 0), text.length());
        return start >= end ? "" : text.substring((int) start, (int) end);
    }
}
