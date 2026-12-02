package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Subqueries used as expressions: scalar subqueries, {@code EXISTS} and {@code IN}.
 *
 * <p>A subquery that reads no column of the enclosing query is run once per execution of the statement. A correlated
 * one is run again for every row of the enclosing query, which it reads through an {@link OuterRow}.
 */
final class Subqueries {

    private Subqueries() {}

    /** A subquery giving one value: null without rows, an error with several. */
    static Typed scalar(Plan plan, OuterRow outer) {
        requireOneColumn(plan);
        Run run = new Run(plan, outer, Subqueries::single);
        return new Typed(run::result, plan.types().get(0), false);
    }

    /** Whether a subquery has rows. */
    static Typed exists(Plan plan, OuterRow outer) {
        Run run = new Run(plan, outer, rows -> rows.next() != null);
        return new Typed(run::result, ExprCompiler.BOOLEAN, false);
    }

    /** Whether a value is among the rows of a one-column subquery, with SQL's three-valued logic. */
    static Typed in(Typed operand, Plan plan, OuterRow outer, boolean negated) {
        requireOneColumn(plan);
        DataType elementType = plan.types().get(0);
        DataType common = ExprCompiler.common(operand.type(), elementType);
        Eval probe = ExprCompiler.coerce(operand, common).eval();
        Eval element = ExprCompiler.coerce(new Typed((row, values) -> row[0], elementType, false), common)
                .eval();
        Run run = new Run(plan, outer, rows -> new Members(rows, element));
        Eval eval = (row, values) -> {
            Members members = (Members) run.result(row, values);
            return members == null ? null : members.test(probe.eval(row, values), negated);
        };
        return new Typed(eval, ExprCompiler.BOOLEAN, false);
    }

    private static void requireOneColumn(Plan plan) {
        if (plan.types().size() != 1) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "subquery must return only one column");
        }
    }

    private static @Nullable Object single(Operator rows) {
        Object[] first = rows.next();
        if (first == null) {
            return null;
        }
        if (rows.next() != null) {
            throw new MimirException(
                    SqlState.CARDINALITY_VIOLATION, "more than one row returned by a subquery used as an expression");
        }
        return first[0];
    }

    /** The row of the enclosing query that a correlated subquery is being evaluated for. */
    static final class OuterRow {
        private static final Object[] NONE = new Object[0];

        private Object[] row = NONE;
        private boolean used;
        private boolean kept;
        private @Nullable Object result;
        private @Nullable Supplier<ExecContext> execution;

        /** Sets where the subquery finds what the current execution runs with, and returns this. */
        OuterRow in(Supplier<ExecContext> current) {
            execution = current;
            return this;
        }

        /** The row the subquery is currently run for. */
        Object[] row() {
            return row;
        }

        /** Records that the subquery reads the enclosing row, so it cannot be run just once. */
        void use() {
            used = true;
        }

        /** Drops the result kept from an execution, so that the next one runs the subquery again. */
        void forget() {
            row = NONE;
            kept = false;
            result = null;
        }
    }

    /** Runs a subquery and reduces its rows to a result, once or for every outer row. */
    private static final class Run {
        private final Plan plan;
        private final OuterRow outer;
        private final Function<Operator, @Nullable Object> reader;

        Run(Plan plan, OuterRow outer, Function<Operator, @Nullable Object> reader) {
            this.plan = plan;
            this.outer = outer;
            this.reader = reader;
        }

        @Nullable
        Object result(Object[] row, Object[] values) {
            if (!outer.kept) {
                outer.row = row;
                plan.root().open(Objects.requireNonNull(outer.execution).get());
                try {
                    outer.result = reader.apply(plan.root());
                } finally {
                    plan.root().close();
                }
                outer.kept = !outer.used;
            }
            return outer.result;
        }
    }

    /** The distinct values of a subquery's only column. */
    private static final class Members {
        private final Set<GroupKey> values = new HashSet<>();
        private boolean empty = true;
        private boolean hasNull;

        Members(Operator rows, Eval element) {
            Object[] none = new Object[0];
            for (Object[] row = rows.next(); row != null; row = rows.next()) {
                Object value = element.eval(row, none);
                empty = false;
                if (value == null) {
                    hasNull = true;
                } else {
                    values.add(new GroupKey(new Object[] {value}));
                }
            }
        }

        @Nullable
        Object test(@Nullable Object probe, boolean negated) {
            if (empty) {
                return negated;
            }
            if (probe == null) {
                return null;
            }
            if (values.contains(new GroupKey(new Object[] {probe}))) {
                return !negated;
            }
            return hasNull ? null : (Object) negated;
        }
    }
}
