package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.catalog.ForeignKey;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.ReferentialAction;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.type.KeyCodec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Enforces the foreign keys for one data-changing statement.
 *
 * <p>The statement reports every row it has written. Checks come after the write they judge and look at every stored
 * version (see {@link KeySearch}), waiting for the transactions in progress that could change the answer: of two
 * transactions that would together leave a referencing row without its referenced row, the one that checks second sees
 * what the other wrote. Most checks wait for the end of the statement, so that a statement may itself put right what it
 * disturbed.
 */
final class Referential {

    private static final Object[] NO_VALUES = new Object[0];

    private final Catalog catalog;
    private final List<Check> referencing = new ArrayList<>();
    private final List<Check> referenced = new ArrayList<>();
    private final Deque<Change> changes = new ArrayDeque<>();
    private final Map<Table, RowRules> rules = new HashMap<>();
    private final ExprCompiler.Params params = new ExprCompiler.Params();
    private boolean applying;

    Referential(Catalog catalog) {
        this.catalog = catalog;
    }

    /**
     * Takes note of a row the statement has inserted, updated or deleted.
     *
     * @param table the table of the row
     * @param before the row as it was, or null if it was inserted
     * @param after the row as it is now stored, or null if it was deleted
     * @param context what the statement runs with
     */
    void written(Table table, Object @Nullable [] before, Object @Nullable [] after, ExecContext context) {
        if (after != null) {
            for (ForeignKey key : catalog.foreignKeys(table)) {
                @Nullable Object[] values = values(after, key, false);
                boolean changed = before == null || !Arrays.equals(encode(key, values), encode(key, before, false));
                if (changed && !hasNull(values)) {
                    referencing.add(new Check(key, values));
                }
            }
        }
        if (before != null) {
            for (ForeignKey key : catalog.referencing(table)) {
                @Nullable Object[] values = values(before, key, true);
                boolean changed = after == null || !Arrays.equals(encode(key, values), encode(key, after, true));
                if (changed && !hasNull(values)) {
                    removed(key, values, after, context);
                }
            }
        }
        apply(context);
    }

    /** Applies the actions waiting, and those they cause in turn, one after the other rather than nested. */
    private void apply(ExecContext context) {
        if (applying) {
            return;
        }
        applying = true;
        try {
            params.executing(context);
            for (Change change = changes.poll(); change != null; change = changes.poll()) {
                change.apply(context);
            }
        } finally {
            applying = false;
        }
    }

    /** Runs the checks left for the end of the statement. */
    void finish(ExecContext context) {
        Transaction transaction = context.transaction();
        for (Check check : referenced) {
            requireUnreferenced(check.key(), check.values(), transaction);
        }
        for (Check check : referencing) {
            ForeignKey key = check.key();
            if (!KeySearch.exists(referencedTable(key), index(key), encode(key, check.values()), transaction)) {
                throw new MimirException(
                        SqlState.FOREIGN_KEY_VIOLATION,
                        "insert or update on table \"" + key.table() + "\" violates foreign key constraint \""
                                + key.name() + "\"");
            }
        }
    }

    /**
     * Deals with a key that a row of a referenced table no longer has.
     *
     * @param after the row as it is now, or null if it was deleted
     */
    private void removed(ForeignKey key, Object[] values, Object @Nullable [] after, ExecContext context) {
        ReferentialAction action = after == null ? key.onDelete() : key.onUpdate();
        if (action == ReferentialAction.RESTRICT) {
            requireUnreferenced(key, values, context.transaction());
        } else if (action == ReferentialAction.NO_ACTION) {
            referenced.add(new Check(key, values));
        } else {
            changes.add(new Change(key, values, after, action));
        }
    }

    private RowRules rules(Table table) {
        return rules.computeIfAbsent(table, each -> new RowRules(each, params));
    }

    /** Fails if a key is gone from the referenced table while rows still reference it. */
    private void requireUnreferenced(ForeignKey key, Object[] values, Transaction transaction) {
        if (KeySearch.exists(referencedTable(key), index(key), encode(key, values), transaction)) {
            return;
        }
        Table table = Objects.requireNonNull(catalog.table(key.table()));
        if (!KeySearch.rows(table, columns(key), values, transaction).isEmpty()) {
            throw new MimirException(
                    SqlState.FOREIGN_KEY_VIOLATION,
                    "update or delete on table \"" + key.referencedTable() + "\" violates foreign key constraint \""
                            + key.name() + "\" on table \"" + key.table() + "\"");
        }
    }

    private Table referencedTable(ForeignKey key) {
        return Objects.requireNonNull(catalog.table(key.referencedTable()));
    }

    private Index index(ForeignKey key) {
        return Objects.requireNonNull(catalog.index(key.referencedIndex()));
    }

    /** The values of a key in a row of the referenced table, or of the referencing one, in key order. */
    private static @Nullable Object[] values(Object[] row, ForeignKey key, boolean referenced) {
        Object[] values = new Object[key.width()];
        for (int i = 0; i < values.length; i++) {
            values[i] = row[referenced ? key.referencedColumn(i) : key.column(i)];
        }
        return values;
    }

    private byte[] encode(ForeignKey key, Object[] row, boolean referenced) {
        return encode(key, values(row, key, referenced));
    }

    /** Encodes key values as the referenced index does. */
    private byte[] encode(ForeignKey key, @Nullable Object[] values) {
        Table table = referencedTable(key);
        Index index = index(key);
        DataType[] types = new DataType[values.length];
        boolean[] descending = new boolean[values.length];
        for (int i = 0; i < values.length; i++) {
            types[i] = table.types()[index.column(i)];
            descending[i] = index.descending(i);
        }
        return KeyCodec.encode(values, values.length, types, descending);
    }

    private static int[] columns(ForeignKey key) {
        int[] columns = new int[key.width()];
        for (int i = 0; i < columns.length; i++) {
            columns[i] = key.column(i);
        }
        return columns;
    }

    private static boolean hasNull(@Nullable Object[] values) {
        return Arrays.asList(values).contains(null);
    }

    /** The referencing rows of a key that is gone, to delete or to change as the foreign key says. */
    private final class Change {
        private final ForeignKey key;
        private final Object[] values;
        private final Object @Nullable [] replacement;
        private final ReferentialAction action;

        Change(ForeignKey key, Object[] values, Object @Nullable [] replacement, ReferentialAction action) {
            this.key = key;
            this.values = values;
            this.replacement = replacement;
            this.action = action;
        }

        void apply(ExecContext context) {
            Transaction transaction = context.transaction();
            Table table = Objects.requireNonNull(catalog.table(key.table()));
            for (KeySearch.Row row : KeySearch.rows(table, columns(key), values, transaction)) {
                context.check();
                if (row.creator() != transaction.xid() && !context.snapshot().committed(row.creator())) {
                    throw transaction.conflict();
                }
                Object[] changed =
                        replacement == null && action == ReferentialAction.CASCADE ? null : changed(table, row);
                boolean written = changed == null
                        ? TableWriter.delete(table, row.tid(), context)
                        : TableWriter.update(table, row.tid(), changed, context) >= 0;
                if (written) {
                    recheck(changed);
                    written(table, row.values(), changed, context);
                }
            }
        }

        /** Has the key the row was given checked even if it is the one it had: that key is the one that went. */
        private void recheck(Object @Nullable [] changed) {
            @Nullable Object[] given = changed == null ? null : values(changed, key, false);
            if (given != null && !hasNull(given)) {
                referencing.add(new Check(key, given));
            }
        }

        /** The referencing row with its key columns replaced: by the new key, by nulls or by their defaults. */
        private Object[] changed(Table table, KeySearch.Row row) {
            Object[] changed = row.values().clone();
            ExprCompiler compiler = new ExprCompiler(Scope.EMPTY, params);
            for (int i = 0; i < key.width(); i++) {
                int column = key.column(i);
                Eval value = null;
                if (action == ReferentialAction.CASCADE) {
                    Object[] source = Objects.requireNonNull(replacement);
                    int from = key.referencedColumn(i);
                    value = (ignored, none) -> source[from];
                } else if (action == ReferentialAction.SET_DEFAULT) {
                    value = Modifier.defaultOf(table, column, compiler);
                }
                changed[column] = value == null ? null : value.eval(changed, NO_VALUES);
            }
            rules(table).apply(changed, NO_VALUES);
            return changed;
        }
    }

    /** A key to check. */
    private static final class Check {
        private final ForeignKey key;
        private final Object[] values;

        Check(ForeignKey key, Object[] values) {
            this.key = key;
            this.values = values;
        }

        ForeignKey key() {
            return key;
        }

        Object[] values() {
            return values;
        }
    }
}
