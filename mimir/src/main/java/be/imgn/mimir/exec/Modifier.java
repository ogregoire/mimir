package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.catalog.Column;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.sql.ast.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

/** Executes {@code INSERT}, {@code UPDATE}, {@code DELETE} and {@code TRUNCATE}. */
final class Modifier {

    private final Catalog catalog;
    private final ExprCompiler.Params params = new ExprCompiler.Params();

    Modifier(Catalog catalog) {
        this.catalog = catalog;
    }

    // ---------------------------------------------------------------- INSERT

    Outcome insert(Statement.Insert insert, Object[] values) {
        Table table = catalog.requireTable(insert.table());
        Statement.OnConflict onConflict = insert.onConflict();
        if (onConflict != null && !onConflict.updates().isEmpty()) {
            throw new MimirException(SqlState.FEATURE_NOT_SUPPORTED, "ON CONFLICT DO UPDATE is not supported yet");
        }
        Plan source = new Planner(catalog, params).query(insert.source());
        int[] targets = targets(table, insert.columns(), source.types().size());
        Eval[] defaults = defaults(table, targets);
        RowRules rules = new RowRules(table, params);
        Returning returning = new Returning(table, table.name(), insert.returning(), params);
        Executor.requireParameters(params.count(), values);
        source.root().open(values);
        long count = 0;
        for (Object[] input = source.root().next();
                input != null;
                input = source.root().next()) {
            Object[] row = new Object[table.columns().size()];
            for (int i = 0; i < row.length; i++) {
                row[i] = defaults[i] == null ? null : defaults[i].eval(row, values);
            }
            for (int i = 0; i < targets.length; i++) {
                row[targets[i]] = input[i];
            }
            rules.apply(row, values);
            if (store(table, row, onConflict != null)) {
                count++;
                returning.add(row, values);
            }
        }
        return returning.outcome(count);
    }

    private static boolean store(Table table, Object[] row, boolean skipConflicts) {
        try {
            TableWriter.insert(table, row);
            return true;
        } catch (MimirException e) {
            if (skipConflicts && SqlState.UNIQUE_VIOLATION.equals(e.sqlState())) {
                return false;
            }
            throw e;
        }
    }

    /** Maps each source column to the table column it feeds. */
    private static int[] targets(Table table, List<String> columns, int sourceWidth) {
        int expected = columns.isEmpty() ? table.columns().size() : columns.size();
        if (sourceWidth > expected) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "INSERT has more expressions than target columns");
        }
        if (!columns.isEmpty() && sourceWidth < expected) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "INSERT has more target columns than expressions");
        }
        int[] targets = new int[sourceWidth];
        boolean[] used = new boolean[table.columns().size()];
        for (int i = 0; i < sourceWidth; i++) {
            targets[i] = columns.isEmpty() ? i : column(table, columns.get(i));
            if (used[targets[i]]) {
                throw new MimirException(
                        SqlState.DUPLICATE_COLUMN, "column \"" + columns.get(i) + "\" specified more than once");
            }
            used[targets[i]] = true;
        }
        return targets;
    }

    private static int column(Table table, String name) {
        int index = table.columnIndex(name);
        if (index < 0) {
            throw new MimirException(
                    SqlState.UNDEFINED_COLUMN,
                    "column \"" + name + "\" of relation \"" + table.name() + "\" does not exist");
        }
        return index;
    }

    /** The expression supplying each column the statement does not set, or null for none. */
    private @Nullable Eval[] defaults(Table table, int[] targets) {
        List<Column> columns = table.columns();
        boolean[] set = new boolean[columns.size()];
        for (int target : targets) {
            set[target] = true;
        }
        ExprCompiler compiler = new ExprCompiler(Scope.EMPTY, params);
        Eval[] defaults = new Eval[columns.size()];
        for (int i = 0; i < defaults.length; i++) {
            Column column = columns.get(i);
            if (set[i]) {
                continue;
            }
            if (column.identity()) {
                int position = i;
                defaults[i] = (row, values) -> nextIdentity(table, position);
            } else if (column.defaultValue() != null) {
                defaults[i] = ExprCompiler.coerce(compiler.compile(column.defaultValue()), column.type())
                        .eval();
            }
        }
        return defaults;
    }

    /** Takes the next identity value, first seeding the counter from the rows already stored. */
    private static Object nextIdentity(Table table, int column) {
        AtomicLong counter = table.identity();
        synchronized (counter) {
            if (counter.get() == Table.IDENTITY_UNKNOWN) {
                long[] max = {0};
                TableWriter.scan(table, (tid, row) -> {
                    if (row[column] instanceof Long value) {
                        max[0] = Math.max(max[0], value);
                    }
                });
                counter.set(max[0]);
            }
            return counter.incrementAndGet();
        }
    }

    // ---------------------------------------------------------------- UPDATE and DELETE

    Outcome update(Statement.Update update, Object[] values) {
        Table table = catalog.requireTable(update.table());
        String qualifier = update.alias() != null ? update.alias() : table.name();
        ExprCompiler compiler = new Planner(catalog, params).compiler(Scope.of(table, qualifier));
        int[] targets = new int[update.assignments().size()];
        Eval[] sources = new Eval[targets.length];
        for (int i = 0; i < targets.length; i++) {
            Statement.Assignment assignment = update.assignments().get(i);
            targets[i] = column(table, assignment.column());
            DataType type = table.types()[targets[i]];
            sources[i] = ExprCompiler.coerce(compiler.compile(assignment.value()), unconstrained(type))
                    .eval();
        }
        Eval condition = update.where() == null ? null : compiler.condition(update.where(), "WHERE");
        RowRules rules = new RowRules(table, params);
        Returning returning = new Returning(table, qualifier, update.returning(), params);
        Executor.requireParameters(params.count(), values);
        List<Match> matches = matches(table, qualifier, update.where(), condition, values);
        for (Match match : matches) {
            Object[] row = match.row().clone();
            for (int i = 0; i < targets.length; i++) {
                row[targets[i]] = sources[i].eval(match.row(), values);
            }
            rules.apply(row, values);
            TableWriter.update(table, match.tid(), match.row(), row);
            returning.add(row, values);
        }
        return returning.outcome(matches.size());
    }

    private static DataType unconstrained(DataType type) {
        return type.kind() == TypeKind.UNKNOWN ? type : DataType.of(type.kind());
    }

    Outcome delete(Statement.Delete delete, Object[] values) {
        Table table = catalog.requireTable(delete.table());
        String qualifier = delete.alias() != null ? delete.alias() : table.name();
        ExprCompiler compiler = new Planner(catalog, params).compiler(Scope.of(table, qualifier));
        Eval condition = delete.where() == null ? null : compiler.condition(delete.where(), "WHERE");
        Returning returning = new Returning(table, qualifier, delete.returning(), params);
        Executor.requireParameters(params.count(), values);
        List<Match> matches = matches(table, qualifier, delete.where(), condition, values);
        for (Match match : matches) {
            TableWriter.delete(table, match.tid(), match.row());
            returning.add(match.row(), values);
        }
        return returning.outcome(matches.size());
    }

    Outcome truncate(Statement.Truncate truncate) {
        Table table = catalog.requireTable(truncate.table());
        for (Match match : matches(table, table.name(), null, null, new Object[0])) {
            TableWriter.delete(table, match.tid(), match.row());
        }
        table.identity().set(Table.IDENTITY_UNKNOWN);
        return Outcome.count(0);
    }

    /** Collects the rows to change before changing any, so a statement never sees its own writes. */
    private List<Match> matches(
            Table table, String qualifier, @Nullable Expr where, @Nullable Eval condition, Object[] values) {
        RowSource indexed = where == null ? null : IndexChooser.choose(table, qualifier, where, params);
        RowSource source = indexed != null ? indexed : new Operators.SeqScan(table);
        Executor.requireParameters(params.count(), values);
        List<Match> matches = new ArrayList<>();
        source.open(values);
        for (Object[] row = source.next(); row != null; row = source.next()) {
            if (condition == null || Boolean.TRUE.equals(condition.eval(row, values))) {
                matches.add(new Match(source.tid(), row));
            }
        }
        return matches;
    }

    /** A row selected for change, with its identifier. */
    private static final class Match {
        private final long tid;
        private final Object[] row;

        Match(long tid, Object[] row) {
            this.tid = tid;
            this.row = row;
        }

        long tid() {
            return tid;
        }

        Object[] row() {
            return row;
        }
    }

    /** Evaluates a {@code RETURNING} list over the rows a statement wrote. */
    private static final class Returning {
        private final List<String> names = new ArrayList<>();
        private final List<DataType> types = new ArrayList<>();
        private final List<Eval> evals = new ArrayList<>();
        private final List<Object[]> rows = new ArrayList<>();

        Returning(Table table, String qualifier, List<Query.SelectItem> items, ExprCompiler.Params params) {
            Scope scope = Scope.of(table, qualifier);
            ExprCompiler compiler = new ExprCompiler(scope, params);
            for (Query.SelectItem item : items) {
                if (item instanceof Query.Output(Expr expr, String alias)) {
                    add(
                            compiler.compile(expr),
                            alias != null ? alias : expr instanceof Expr.Column c ? c.name() : "?column?");
                } else {
                    for (Scope.Entry entry : scope.entries()) {
                        add(compiler.compile(new Expr.Column(null, entry.name())), entry.name());
                    }
                }
            }
        }

        private void add(Typed typed, String name) {
            names.add(name);
            types.add(typed.type().kind() == TypeKind.UNKNOWN ? ExprCompiler.TEXT : typed.type());
            evals.add(typed.eval());
        }

        void add(Object[] row, Object[] values) {
            if (evals.isEmpty()) {
                return;
            }
            Object[] result = new Object[evals.size()];
            for (int i = 0; i < result.length; i++) {
                result[i] = evals.get(i).eval(row, values);
            }
            rows.add(result);
        }

        Outcome outcome(long count) {
            return new Outcome(names, types, rows, count);
        }
    }
}
