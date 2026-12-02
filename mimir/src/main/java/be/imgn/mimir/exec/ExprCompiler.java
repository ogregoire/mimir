package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.BinaryOp;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.type.Casts;
import be.imgn.mimir.type.Values;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.BinaryOperator;
import java.util.function.IntPredicate;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Compiles AST expressions into typed {@link Eval} closures.
 *
 * <p>Types are resolved here: operands are brought to a common type, string literals and parameters take the type their
 * context asks for, and constant subexpressions are folded.
 */
final class ExprCompiler {

    static final DataType BOOLEAN = DataType.of(TypeKind.BOOLEAN);
    static final DataType TEXT = DataType.of(TypeKind.TEXT);
    static final DataType INTEGER = DataType.of(TypeKind.INTEGER);
    static final DataType BIGINT = DataType.of(TypeKind.BIGINT);
    static final DataType UNKNOWN = DataType.of(TypeKind.UNKNOWN);

    private static final Map<Class<? extends Expr>, BiFunction<ExprCompiler, Expr, Typed>> HANDLERS = Map.ofEntries(
            Map.entry(Expr.Literal.class, (c, e) -> literal((Expr.Literal) e)),
            Map.entry(Expr.Column.class, (c, e) -> c.column((Expr.Column) e)),
            Map.entry(Expr.Param.class, (c, e) -> c.param((Expr.Param) e)),
            Map.entry(Expr.Negate.class, (c, e) -> c.negate((Expr.Negate) e)),
            Map.entry(Expr.Not.class, (c, e) -> c.not((Expr.Not) e)),
            Map.entry(Expr.Binary.class, (c, e) -> c.binary((Expr.Binary) e)),
            Map.entry(Expr.IsNull.class, (c, e) -> c.isNull((Expr.IsNull) e)),
            Map.entry(Expr.Between.class, (c, e) -> c.between((Expr.Between) e)),
            Map.entry(Expr.InList.class, (c, e) -> c.inList((Expr.InList) e)),
            Map.entry(Expr.Like.class, (c, e) -> c.like((Expr.Like) e)),
            Map.entry(Expr.Case.class, (c, e) -> c.caseExpr((Expr.Case) e)),
            Map.entry(Expr.Cast.class, (c, e) -> coerce(c.compile(((Expr.Cast) e).operand()), ((Expr.Cast) e).type())),
            Map.entry(Expr.Call.class, (c, e) -> c.call((Expr.Call) e)),
            Map.entry(Expr.Subquery.class, (c, e) -> c.subquery((Expr.Subquery) e)),
            Map.entry(Expr.Exists.class, (c, e) -> c.exists((Expr.Exists) e)),
            Map.entry(Expr.InQuery.class, (c, e) -> c.inQuery((Expr.InQuery) e)));
    private static final Map<TypeKind, Integer> NUMERIC_RANK = new EnumMap<>(TypeKind.class);
    private static final Map<TypeKind, Integer> TEMPORAL_RANK = new EnumMap<>(TypeKind.class);
    private static final Map<TypeKind, UnaryOperator<Object>> NEGATIONS = new EnumMap<>(TypeKind.class);
    private static final String REGEX_SPECIALS = "\\.[]{}()*+-?^$|";

    private final Scope scope;
    private final Map<Expr, Slot> slots;
    private final boolean grouped;
    private final Params params;
    private final @Nullable SubqueryPlanner planner;
    private final @Nullable Outer outer;

    static {
        List<TypeKind> numeric = List.of(
                TypeKind.SMALLINT, TypeKind.INTEGER, TypeKind.BIGINT, TypeKind.NUMERIC, TypeKind.REAL, TypeKind.DOUBLE);
        for (int i = 0; i < numeric.size(); i++) {
            NUMERIC_RANK.put(numeric.get(i), i);
        }
        List<TypeKind> temporal = List.of(TypeKind.DATE, TypeKind.TIMESTAMP, TypeKind.TIMESTAMPTZ);
        for (int i = 0; i < temporal.size(); i++) {
            TEMPORAL_RANK.put(temporal.get(i), i);
        }
        NEGATIONS.put(TypeKind.BIGINT, v -> Math.negateExact((Long) v));
        NEGATIONS.put(TypeKind.DOUBLE, v -> -(Double) v);
        NEGATIONS.put(TypeKind.NUMERIC, v -> ((BigDecimal) v).negate());
    }

    /**
     * Creates a compiler.
     *
     * @param scope the columns of the input row
     * @param slots subexpressions already computed by the input, with their row positions
     * @param grouped whether a column outside {@code slots} is a grouping error
     * @param params collects the parameters the statement uses
     */
    ExprCompiler(Scope scope, Map<Expr, Slot> slots, boolean grouped, Params params) {
        this(scope, slots, grouped, params, null, null);
    }

    ExprCompiler(Scope scope, Params params) {
        this(scope, Map.of(), false, params);
    }

    private ExprCompiler(
            Scope scope,
            Map<Expr, Slot> slots,
            boolean grouped,
            Params params,
            @Nullable SubqueryPlanner planner,
            @Nullable Outer outer) {
        this.scope = scope;
        this.slots = slots;
        this.grouped = grouped;
        this.params = params;
        this.planner = planner;
        this.outer = outer;
    }

    /**
     * Returns a compiler like this one that also accepts subqueries.
     *
     * @param subqueries plans the subqueries
     * @param enclosing where columns this compiler's scope lacks are looked up, or null at the top level
     */
    ExprCompiler with(SubqueryPlanner subqueries, @Nullable Outer enclosing) {
        return new ExprCompiler(scope, slots, grouped, params, subqueries, enclosing);
    }

    /**
     * Returns a compiler for the rows of an aggregation of this compiler's rows.
     *
     * @param computed the grouping keys and aggregates, with their positions in the aggregated row
     */
    ExprCompiler grouped(Map<Expr, Slot> computed) {
        return new ExprCompiler(scope, computed, true, params, planner, outer);
    }

    Typed compile(Expr expr) {
        Slot slot = slots.get(expr);
        if (slot != null) {
            int index = slot.index();
            return new Typed((row, values) -> row[index], slot.type(), false);
        }
        return Objects.requireNonNull(HANDLERS.get(expr.getClass())).apply(this, expr);
    }

    /** Compiles a condition, which must be boolean. */
    Eval condition(Expr expr, String clause) {
        Typed typed = compile(expr);
        TypeKind kind = typed.type().kind();
        if (kind != TypeKind.BOOLEAN && kind != TypeKind.UNKNOWN) {
            throw new MimirException(
                    SqlState.DATATYPE_MISMATCH, "argument of " + clause + " must be type boolean, not type " + kind);
        }
        return coerce(typed, BOOLEAN).eval();
    }

    /** Converts an expression to a type, checking that the cast exists. */
    static Typed coerce(Typed value, DataType target) {
        TypeKind from = value.type().kind();
        if (from == target.kind() && target.precision() == DataType.UNLIMITED) {
            return value;
        }
        if (!Casts.exists(from, target.kind())) {
            throw new MimirException(SqlState.CANNOT_COERCE, "cannot cast type " + from + " to " + target.kind());
        }
        Eval eval = value.eval();
        Eval cast = (row, values) -> {
            Object v = eval.eval(row, values);
            return v == null ? null : Casts.cast(v, target);
        };
        return new Typed(cast, target, value.constant()).folded();
    }

    /** The type two operands are brought to before being compared or combined. */
    static DataType common(DataType left, DataType right) {
        TypeKind a = left.kind();
        TypeKind b = right.kind();
        if (a == TypeKind.UNKNOWN || b == TypeKind.UNKNOWN) {
            TypeKind known = a == TypeKind.UNKNOWN ? b : a;
            return known == TypeKind.UNKNOWN ? TEXT : DataType.of(known);
        }
        if (a == b) {
            return DataType.of(a);
        }
        TypeKind wider = wider(NUMERIC_RANK, a, b);
        if (wider == null) {
            wider = wider(TEMPORAL_RANK, a, b);
        }
        if (wider == null) {
            throw new MimirException(SqlState.UNDEFINED_FUNCTION, "types " + a + " and " + b + " cannot be matched");
        }
        return DataType.of(wider);
    }

    static boolean isNumeric(TypeKind kind) {
        return NUMERIC_RANK.containsKey(kind);
    }

    private static @Nullable TypeKind wider(Map<TypeKind, Integer> ranks, TypeKind a, TypeKind b) {
        Integer rankA = ranks.get(a);
        Integer rankB = ranks.get(b);
        if (rankA == null || rankB == null) {
            return null;
        }
        return rankA >= rankB ? a : b;
    }

    private static Typed literal(Expr.Literal literal) {
        Object value = literal.value();
        if (value instanceof Long number) {
            boolean small = number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE;
            return Typed.constant(number, small ? INTEGER : BIGINT);
        }
        if (value instanceof BigDecimal) {
            return Typed.constant(value, DataType.of(TypeKind.NUMERIC));
        }
        return Typed.constant(value, value instanceof Boolean ? BOOLEAN : UNKNOWN);
    }

    private Typed column(Expr.Column column) {
        Outer enclosing = outer;
        if (enclosing != null && scope.matches(column.qualifier(), column.name()) == 0) {
            return enclosing.column(column);
        }
        Slot slot = grouped ? groupingKey(column) : null;
        if (slot != null) {
            int index = slot.index();
            return new Typed((row, values) -> row[index], slot.type(), false);
        }
        if (grouped) {
            throw new MimirException(
                    SqlState.GROUPING_ERROR,
                    "column \"" + column.name()
                            + "\" must appear in the GROUP BY clause or be used in an aggregate function");
        }
        int index = scope.resolve(column.qualifier(), column.name());
        return new Typed((row, values) -> row[index], scope.entries().get(index).type(), false);
    }

    /** Finds the grouping key that names the same column in other words, such as with a qualifier. */
    private @Nullable Slot groupingKey(Expr.Column column) {
        if (scope.matches(column.qualifier(), column.name()) != 1) {
            return null;
        }
        int position = scope.resolve(column.qualifier(), column.name());
        for (Map.Entry<Expr, Slot> entry : slots.entrySet()) {
            if (entry.getKey() instanceof Expr.Column(String qualifier, String name)
                    && scope.matches(qualifier, name) == 1
                    && scope.resolve(qualifier, name) == position) {
                return entry.getValue();
            }
        }
        return null;
    }

    private Typed param(Expr.Param param) {
        int index = param.index() - 1;
        params.use(param.index());
        return new Typed((row, values) -> values[index], UNKNOWN, false);
    }

    private Typed negate(Expr.Negate negate) {
        Typed operand = compile(negate.operand());
        UnaryOperator<Object> negation =
                NEGATIONS.get(Casts.physical(operand.type().kind()));
        if (negation == null) {
            throw new MimirException(
                    SqlState.UNDEFINED_FUNCTION,
                    "operator does not exist: - " + operand.type().kind());
        }
        Eval eval = operand.eval();
        Eval result = (row, values) -> {
            Object v = eval.eval(row, values);
            return v == null ? null : negation.apply(v);
        };
        return new Typed(result, operand.type(), operand.constant()).folded();
    }

    private Typed not(Expr.Not not) {
        return new Typed(Ops.not(condition(not.operand(), "NOT")), BOOLEAN, false);
    }

    private Typed binary(Expr.Binary binary) {
        BinaryOp op = binary.op();
        if (op == BinaryOp.AND || op == BinaryOp.OR) {
            Eval left = condition(binary.left(), op.symbol());
            Eval right = condition(binary.right(), op.symbol());
            return new Typed(op == BinaryOp.AND ? Ops.and(left, right) : Ops.or(left, right), BOOLEAN, false);
        }
        Typed left = compile(binary.left());
        Typed right = compile(binary.right());
        boolean constant = left.constant() && right.constant();
        if (op == BinaryOp.CONCAT) {
            Eval concat =
                    Ops.strict(coerce(left, TEXT).eval(), coerce(right, TEXT).eval(), (a, b) -> (String) a + b);
            return new Typed(concat, TEXT, constant).folded();
        }
        DataType common = common(left.type(), right.type());
        Eval a = coerce(left, common).eval();
        Eval b = coerce(right, common).eval();
        IntPredicate test = Ops.comparison(op);
        if (test != null) {
            return new Typed(Ops.strict(a, b, (x, y) -> test.test(Values.compare(x, y))), BOOLEAN, constant).folded();
        }
        return arithmetic(op, common, a, b, constant);
    }

    private static Typed arithmetic(BinaryOp op, DataType type, Eval left, Eval right, boolean constant) {
        TypeKind physical = Casts.physical(type.kind());
        BinaryOperator<Object> function = Ops.arithmetic(physical, op);
        if (function == null) {
            throw new MimirException(
                    SqlState.UNDEFINED_FUNCTION,
                    "operator does not exist: " + type.kind() + " " + op.symbol() + " " + type.kind());
        }
        BinaryOperator<Object> checked =
                physical == type.kind() ? function : (x, y) -> Casts.cast(function.apply(x, y), type);
        return new Typed(Ops.strict(left, right, checked), type, constant).folded();
    }

    private Typed isNull(Expr.IsNull isNull) {
        Eval operand = compile(isNull.operand()).eval();
        boolean negated = isNull.negated();
        return new Typed((row, values) -> (operand.eval(row, values) == null) != negated, BOOLEAN, false);
    }

    private Typed between(Expr.Between between) {
        Expr range = new Expr.Binary(
                BinaryOp.AND,
                new Expr.Binary(BinaryOp.GE, between.operand(), between.low()),
                new Expr.Binary(BinaryOp.LE, between.operand(), between.high()));
        return compile(between.negated() ? new Expr.Not(range) : range);
    }

    private Typed inList(Expr.InList in) {
        Typed operand = compile(in.operand());
        List<Typed> items = new ArrayList<>();
        DataType common = operand.type();
        for (Expr item : in.items()) {
            Typed compiled = compile(item);
            items.add(compiled);
            common = common(common, compiled.type());
        }
        Eval probe = coerce(operand, common).eval();
        Eval[] candidates = new Eval[items.size()];
        for (int i = 0; i < candidates.length; i++) {
            candidates[i] = coerce(items.get(i), common).eval();
        }
        boolean negated = in.negated();
        return new Typed(
                (row, values) -> in(probe.eval(row, values), candidates, row, values, negated), BOOLEAN, false);
    }

    private static @Nullable Object in(
            @Nullable Object probe, Eval[] candidates, Object[] row, Object[] values, boolean negated) {
        if (probe == null) {
            return null;
        }
        boolean sawNull = false;
        for (Eval candidate : candidates) {
            Object value = candidate.eval(row, values);
            if (value == null) {
                sawNull = true;
            } else if (Values.equal(probe, value)) {
                return !negated;
            }
        }
        return sawNull ? null : (Object) negated;
    }

    private Typed like(Expr.Like like) {
        Eval text = coerce(compile(like.operand()), TEXT).eval();
        Typed pattern = coerce(compile(like.pattern()), TEXT);
        int flags = Pattern.DOTALL | (like.caseInsensitive() ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
        boolean negated = like.negated();
        if (pattern.constant() && pattern.value() instanceof String constant) {
            Pattern compiled = Pattern.compile(likeToRegex(constant), flags);
            return new Typed(
                    (row, values) -> {
                        Object value = text.eval(row, values);
                        return value == null
                                ? null
                                : (Object) (compiled.matcher((String) value).matches() != negated);
                    },
                    BOOLEAN,
                    false);
        }
        Eval dynamic = Ops.strict(
                text,
                pattern.eval(),
                (value, p) -> Pattern.compile(likeToRegex((String) p), flags)
                                .matcher((String) value)
                                .matches()
                        != negated);
        return new Typed(dynamic, BOOLEAN, false);
    }

    private static String likeToRegex(String pattern) {
        StringBuilder regex = new StringBuilder();
        boolean escaped = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (!escaped && c == '\\' && i + 1 < pattern.length()) {
                escaped = true;
            } else if (!escaped && c == '%') {
                regex.append(".*");
            } else if (!escaped && c == '_') {
                regex.append('.');
            } else {
                regex.append(REGEX_SPECIALS.indexOf(c) >= 0 ? "\\" : "").append(c);
                escaped = false;
            }
        }
        return regex.toString();
    }

    private Typed caseExpr(Expr.Case expr) {
        List<Eval> conditions = new ArrayList<>();
        List<Typed> results = new ArrayList<>();
        DataType type = UNKNOWN;
        for (Expr.When when : expr.whens()) {
            Expr condition = expr.operand() == null
                    ? when.condition()
                    : new Expr.Binary(BinaryOp.EQ, expr.operand(), when.condition());
            conditions.add(condition(condition, "CASE/WHEN"));
            Typed result = compile(when.result());
            results.add(result);
            type = commonResult(type, result.type());
        }
        Typed otherwise = expr.otherwise() == null ? Typed.constant(null, UNKNOWN) : compile(expr.otherwise());
        type = commonResult(type, otherwise.type());
        if (type.kind() == TypeKind.UNKNOWN) {
            type = TEXT;
        }
        Eval[] tests = conditions.toArray(Eval[]::new);
        Eval[] values = new Eval[tests.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = coerce(results.get(i), type).eval();
        }
        Eval fallback = coerce(otherwise, type).eval();
        return new Typed((row, p) -> evalCase(tests, values, fallback, row, p), type, false);
    }

    /** Like {@link #common}, but an unknown type gives way instead of becoming text. */
    static DataType commonResult(DataType current, DataType next) {
        if (current.kind() == TypeKind.UNKNOWN) {
            return next;
        }
        return next.kind() == TypeKind.UNKNOWN ? current : common(current, next);
    }

    private static @Nullable Object evalCase(Eval[] tests, Eval[] values, Eval fallback, Object[] row, Object[] p) {
        for (int i = 0; i < tests.length; i++) {
            if (Boolean.TRUE.equals(tests[i].eval(row, p))) {
                return values[i].eval(row, p);
            }
        }
        return fallback.eval(row, p);
    }

    private Typed call(Expr.Call call) {
        String name = call.name().toLowerCase(Locale.ROOT);
        if (Aggregates.isAggregate(name)) {
            throw new MimirException(SqlState.GROUPING_ERROR, "aggregate functions are not allowed here");
        }
        List<Typed> args = new ArrayList<>();
        for (Expr arg : call.args()) {
            args.add(compile(arg));
        }
        return Functions.compile(name, args);
    }

    private Typed subquery(Expr.Subquery subquery) {
        Subqueries.OuterRow row = new Subqueries.OuterRow();
        return Subqueries.scalar(plan(subquery.query(), row), row.in(params::context));
    }

    private Typed exists(Expr.Exists exists) {
        Subqueries.OuterRow row = new Subqueries.OuterRow();
        return Subqueries.exists(plan(exists.query(), row), row.in(params::context));
    }

    private Typed inQuery(Expr.InQuery in) {
        Subqueries.OuterRow row = new Subqueries.OuterRow();
        Typed operand = compile(in.operand());
        return Subqueries.in(operand, plan(in.query(), row), row.in(params::context), in.negated());
    }

    private Plan plan(Query query, Subqueries.OuterRow row) {
        if (planner == null) {
            throw new MimirException(SqlState.FEATURE_NOT_SUPPORTED, "subqueries are not allowed in this context");
        }
        Plan plan = planner.plan(query, new Outer(this, row));
        params.onReset(row::forget);
        return plan;
    }

    /** Plans the subqueries found in expressions. */
    @FunctionalInterface
    interface SubqueryPlanner {

        /**
         * Plans a subquery.
         *
         * @param query the subquery
         * @param outer the enclosing query, for the columns the subquery takes from it
         * @return its plan
         */
        Plan plan(Query query, Outer outer);
    }

    /**
     * The query enclosing a subquery.
     *
     * @param compiler compiles expressions over the enclosing query's rows
     * @param row holds the enclosing row while the subquery runs
     */
    record Outer(ExprCompiler compiler, Subqueries.OuterRow row) {

        /** Compiles a column of the enclosing query for use inside the subquery, which becomes correlated. */
        Typed column(Expr.Column column) {
            Typed typed = compiler.compile(column);
            Eval eval = typed.eval();
            Subqueries.OuterRow holder = row;
            holder.use();
            return new Typed((inner, values) -> eval.eval(holder.row(), values), typed.type(), false);
        }
    }

    /** A subexpression whose value the input row already holds. */
    record Slot(int index, DataType type) {}

    /** Records which parameters a statement uses. */
    static final class Params {
        private final List<Runnable> resets = new ArrayList<>();
        private int count;
        private @Nullable ExecContext context;

        /** Tells the compiled expressions what the execution that starts now runs with. */
        void executing(ExecContext current) {
            context = current;
        }

        /** What the current execution runs with; subqueries open their plans with it. */
        ExecContext context() {
            return Objects.requireNonNull(context);
        }

        /** Registers what must be forgotten between two executions of the compiled statement. */
        void onReset(Runnable reset) {
            resets.add(reset);
        }

        /** Forgets what an execution computed, so that the next one starts afresh. */
        void reset() {
            resets.forEach(Runnable::run);
        }

        void use(int index) {
            count = Math.max(count, index);
        }

        int count() {
            return count;
        }
    }
}
