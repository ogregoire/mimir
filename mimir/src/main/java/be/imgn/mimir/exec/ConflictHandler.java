package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Stores the rows of an {@code INSERT}, applying its {@code ON CONFLICT} clause if it has one.
 *
 * <p>With a conflict target, the unique index on exactly those columns arbitrates: a new row whose key is already there
 * is skipped ({@code DO NOTHING}) or turns into an update of the stored row ({@code DO UPDATE}), whose expressions see
 * the stored row under the table's name and the new one as {@code excluded}. Violations of other unique indexes still
 * fail. Without a target, {@code DO NOTHING} skips a row that violates any unique index.
 */
final class ConflictHandler {

    private static final String EXCLUDED = "excluded";

    private final Table table;
    private final RowRules rules;
    private final boolean skipAnyViolation;
    private final @Nullable Index arbiter;
    private final @Nullable IndexScan lookup;
    private final int[] targets;
    private final Eval[] sources;
    private final @Nullable Eval condition;
    private final Set<Long> written = new HashSet<>();

    /**
     * Creates the handler of one statement.
     *
     * @param table the table inserted into
     * @param clause the {@code ON CONFLICT} clause, or null
     * @param rules the constraints of the table
     * @param planner compiles the expressions of {@code DO UPDATE}
     */
    ConflictHandler(Table table, Statement.@Nullable OnConflict clause, RowRules rules, Planner planner) {
        this.table = table;
        this.rules = rules;
        List<Statement.Assignment> updates = clause == null ? List.of() : clause.updates();
        skipAnyViolation = clause != null && clause.columns().isEmpty();
        if (skipAnyViolation && !updates.isEmpty()) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "ON CONFLICT DO UPDATE requires a conflict target");
        }
        arbiter = clause == null || skipAnyViolation ? null : arbiter(table, clause.columns());
        lookup = arbiter == null ? null : lookup(table, arbiter);
        Scope scope = Scope.of(table, table.name()).plusQualifiedOnly(Scope.of(table, EXCLUDED));
        ExprCompiler compiler = planner.compiler(scope);
        targets = new int[updates.size()];
        sources = new Eval[targets.length];
        for (int i = 0; i < targets.length; i++) {
            targets[i] = Modifier.column(table, updates.get(i).column());
            DataType type = table.types()[targets[i]];
            sources[i] = ExprCompiler.coerce(compiler.compile(updates.get(i).value()), Modifier.unconstrained(type))
                    .eval();
        }
        condition = clause == null || clause.where() == null ? null : compiler.condition(clause.where(), "WHERE");
    }

    /**
     * Stores a new row that already satisfies the table's constraints.
     *
     * @param row the row to insert
     * @param context what the statement runs with
     * @return the row now stored, which is the updated one after a conflict, or null if nothing was written
     */
    Object @Nullable [] store(Object[] row, ExecContext context) {
        IndexScan scan = lookup;
        if (scan != null) {
            scan.open(context.seeingOwnCommand(row));
            Object[] existing = scan.next();
            scan.close();
            if (existing != null) {
                return targets.length == 0 ? null : update(scan.tid(), existing, row, context);
            }
            requireUnseen(row, context);
        }
        try {
            written.add(TableWriter.insert(table, row, context));
            return row;
        } catch (MimirException e) {
            if (skipAnyViolation && SqlState.UNIQUE_VIOLATION.equals(e.sqlState())) {
                return null;
            }
            throw e;
        }
    }

    private Object @Nullable [] update(long tid, Object[] existing, Object[] proposed, ExecContext context) {
        Object[] values = context.params();
        if (written.contains(tid)) {
            throw new MimirException(
                    SqlState.CARDINALITY_VIOLATION, "ON CONFLICT DO UPDATE command cannot affect row a second time");
        }
        Object[] both = new Object[existing.length + proposed.length];
        System.arraycopy(existing, 0, both, 0, existing.length);
        System.arraycopy(proposed, 0, both, existing.length, proposed.length);
        if (condition != null && !Boolean.TRUE.equals(condition.eval(both, values))) {
            return null;
        }
        Object[] updated = existing.clone();
        for (int i = 0; i < targets.length; i++) {
            updated[targets[i]] = sources[i].eval(both, values);
        }
        rules.apply(updated, values);
        written.add(TableWriter.update(table, tid, updated, context));
        return updated;
    }

    /**
     * Fails if a row with the arbiter key exists that the statement cannot see: it was committed after the snapshot was
     * taken, so the statement must be run again or, under REPEATABLE READ, the transaction fails.
     */
    private void requireUnseen(Object[] row, ExecContext context) {
        Index index = arbiter;
        if (index != null && TableWriter.exists(table, index, row, context)) {
            throw context.transaction().conflict();
        }
    }

    /** Finds the unique index on exactly the given columns, in any order. */
    private static Index arbiter(Table table, List<String> columns) {
        Set<Integer> wanted = new HashSet<>();
        for (String column : columns) {
            wanted.add(Modifier.column(table, column));
        }
        for (Index index : table.indexes()) {
            Set<Integer> covered = new HashSet<>();
            for (int i = 0; i < index.width(); i++) {
                covered.add(index.column(i));
            }
            if (index.unique() && covered.equals(wanted)) {
                return index;
            }
        }
        throw new MimirException(
                SqlState.INVALID_COLUMN_REFERENCE,
                "there is no unique or exclusion constraint matching the ON CONFLICT specification");
    }

    /** A scan for the row whose key equals that of the row passed to {@code open} in place of the parameters. */
    private static IndexScan lookup(Table table, Index index) {
        Eval[] key = new Eval[index.width()];
        for (int i = 0; i < key.length; i++) {
            int column = index.column(i);
            key[i] = (ignored, row) -> row[column];
        }
        return new IndexScan(table, index, key, null, null);
    }
}
