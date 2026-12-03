package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.catalog.Column;
import be.imgn.mimir.catalog.ForeignKey;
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

    Outcome insert(Statement.Insert insert, ExecContext context) {
        Object[] values = context.params();
        params.executing(context);
        Table table = catalog.requireTable(insert.table());
        Planner planner = new Planner(catalog, params);
        Plan source = planner.query(insert.source());
        int[] targets = targets(table, insert.columns(), source.types().size());
        Eval[] defaults = defaults(table, targets);
        RowRules rules = new RowRules(table, params);
        Referential referential = new Referential(catalog);
        ConflictHandler conflicts = new ConflictHandler(table, insert.onConflict(), rules, planner, referential);
        Returning returning = new Returning(table, table.name(), insert.returning(), params);
        Executor.requireParameters(params.count(), values);
        long count = 0;
        for (Object[] input : rows(source, context)) {
            context.check();
            Object[] row = new Object[table.columns().size()];
            for (int i = 0; i < row.length; i++) {
                row[i] = defaults[i] == null ? null : defaults[i].eval(row, values);
            }
            for (int i = 0; i < targets.length; i++) {
                row[targets[i]] = input[i];
            }
            rules.apply(row, values);
            Object[] stored = conflicts.store(row, context);
            if (stored != null) {
                count++;
                returning.add(stored, values);
            }
        }
        referential.finish(context);
        return returning.outcome(count);
    }

    /** Reads the whole source before any row is written, so a statement never sees its own writes. */
    private static List<Object[]> rows(Plan source, ExecContext context) {
        List<Object[]> rows = new ArrayList<>();
        source.root().open(context);
        for (Object[] row = source.root().next();
                row != null;
                row = source.root().next()) {
            rows.add(row);
        }
        source.root().close();
        return rows;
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

    static int column(Table table, String name) {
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
        boolean[] set = new boolean[table.columns().size()];
        for (int target : targets) {
            set[target] = true;
        }
        ExprCompiler compiler = new ExprCompiler(Scope.EMPTY, params);
        Eval[] defaults = new Eval[set.length];
        for (int i = 0; i < defaults.length; i++) {
            defaults[i] = set[i] ? null : defaultOf(table, i, compiler);
        }
        return defaults;
    }

    /** The expression that gives a column its value when a statement gives none, or null if it is then null. */
    static @Nullable Eval defaultOf(Table table, int position, ExprCompiler compiler) {
        Column column = table.columns().get(position);
        if (column.identity()) {
            return (row, values) -> nextIdentity(table, position);
        }
        if (column.defaultValue() != null) {
            return ExprCompiler.coerce(compiler.compile(column.defaultValue()), column.type())
                    .eval();
        }
        return null;
    }

    /** Takes the next identity value, first seeding the counter from the rows already stored. */
    static Object nextIdentity(Table table, int column) {
        AtomicLong counter = table.identity();
        synchronized (counter) {
            if (counter.get() == Table.IDENTITY_UNKNOWN) {
                long[] max = {0};
                TableWriter.scan(table, (tid, row, live) -> {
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

    Outcome update(Statement.Update update, ExecContext context) {
        Object[] values = context.params();
        params.executing(context);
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
        List<Match> matches = matches(table, qualifier, update.where(), condition, context);
        Referential referential = new Referential(catalog);
        long count = 0;
        for (Match match : matches) {
            context.check();
            Object[] row = match.row().clone();
            for (int i = 0; i < targets.length; i++) {
                row[targets[i]] = sources[i].eval(match.row(), values);
            }
            rules.apply(row, values);
            if (TableWriter.update(table, match.tid(), row, context) >= 0) {
                count++;
                returning.add(row, values);
                referential.written(table, match.row(), row, context);
            }
        }
        referential.finish(context);
        return returning.outcome(count);
    }

    static DataType unconstrained(DataType type) {
        return type.kind() == TypeKind.UNKNOWN ? type : DataType.of(type.kind());
    }

    Outcome delete(Statement.Delete delete, ExecContext context) {
        Object[] values = context.params();
        params.executing(context);
        Table table = catalog.requireTable(delete.table());
        String qualifier = delete.alias() != null ? delete.alias() : table.name();
        ExprCompiler compiler = new Planner(catalog, params).compiler(Scope.of(table, qualifier));
        Eval condition = delete.where() == null ? null : compiler.condition(delete.where(), "WHERE");
        Returning returning = new Returning(table, qualifier, delete.returning(), params);
        Executor.requireParameters(params.count(), values);
        List<Match> matches = matches(table, qualifier, delete.where(), condition, context);
        Referential referential = new Referential(catalog);
        long count = 0;
        for (Match match : matches) {
            context.check();
            if (TableWriter.delete(table, match.tid(), context)) {
                count++;
                returning.add(match.row(), values);
                referential.written(table, match.row(), null, context);
            }
        }
        referential.finish(context);
        return returning.outcome(count);
    }

    Outcome truncate(Statement.Truncate truncate, ExecContext context) {
        Table table = catalog.requireTable(truncate.table());
        for (ForeignKey key : catalog.referencing(table)) {
            if (!key.table().equals(table.name())) {
                throw new MimirException(
                        SqlState.FEATURE_NOT_SUPPORTED,
                        "cannot truncate table \"" + table.name() + "\" referenced in foreign key constraint \""
                                + key.name() + "\" of table \"" + key.table() + "\"");
            }
        }
        for (Match match : matches(table, table.name(), null, null, context)) {
            TableWriter.delete(table, match.tid(), context);
        }
        table.identity().set(Table.IDENTITY_UNKNOWN);
        return Outcome.count(0);
    }

    /** Collects the rows to change before changing any, so a statement never sees its own writes. */
    private List<Match> matches(
            Table table, String qualifier, @Nullable Expr where, @Nullable Eval condition, ExecContext context) {
        Object[] values = context.params();
        RowSource indexed = where == null ? null : IndexChooser.choose(table, qualifier, where, params);
        RowSource source = indexed != null ? indexed : new Operators.SeqScan(table);
        Executor.requireParameters(params.count(), values);
        List<Match> matches = new ArrayList<>();
        source.open(context);
        for (Object[] row = source.next(); row != null; row = source.next()) {
            if (condition == null || Boolean.TRUE.equals(condition.eval(row, values))) {
                matches.add(new Match(source.tid(), row));
            }
        }
        source.close();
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
