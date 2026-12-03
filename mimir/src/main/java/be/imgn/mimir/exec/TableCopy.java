package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Alteration;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.tx.TupleHeader;
import be.imgn.mimir.type.Casts;
import be.imgn.mimir.type.RowCodec;
import java.lang.foreign.MemorySegment;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Writes the rows of a table again for an alteration that changes its stored columns.
 *
 * <p>Every stored version is read, whoever can see it, converted to the new columns and stored in the heap of the
 * altered table under the header it had, so that every snapshot goes on seeing what it saw. A version nobody deleted
 * must satisfy the altered table's rules; a deleted one that cannot be converted is left out. All the indexes of the
 * altered table are filled on the way. The table as it was is not touched: if the alteration does not commit, it is
 * simply still there.
 */
final class TableCopy {

    private static final Object[] NO_VALUES = new Object[0];

    private final Table from;
    private final Table to;
    private final List<Index> indexes;
    private final ExecContext context;
    private final RowRules rules;
    private final @Nullable Eval[] values;
    private boolean live;

    TableCopy(Table from, Table to, List<Index> indexes, List<Alteration.Source> sources, ExecContext context) {
        this.from = from;
        this.to = to;
        this.indexes = indexes;
        this.context = context;
        ExprCompiler.Params params = new ExprCompiler.Params();
        params.executing(context);
        this.rules = new RowRules(to, params);
        this.values = new Eval[sources.size()];
        ExprCompiler old = new ExprCompiler(Scope.of(from, from.name()), params);
        ExprCompiler none = new ExprCompiler(Scope.EMPTY, params);
        for (int i = 0; i < values.length; i++) {
            values[i] = value(sources.get(i), i, old, none);
        }
        if (params.count() > 0) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "parameters are not allowed in ALTER TABLE");
        }
    }

    void run() {
        HeapCursor cursor = from.heap().cursor();
        while (cursor.next()) {
            context.check();
            MemorySegment page = cursor.page();
            long offset = cursor.offset();
            live = TupleHeader.xmax(page, offset) == TupleHeader.NONE;
            Object[] row = converted(TableWriter.decode(from, page, offset, cursor.length()));
            if (row != null) {
                byte[] tuple = RowCodec.encode(row, to.types(), TupleHeader.SIZE);
                MemorySegment.copy(page, offset, MemorySegment.ofArray(tuple), 0, TupleHeader.SIZE);
                long tid = to.heap().insert(MemorySegment.ofArray(tuple));
                for (Index index : indexes) {
                    TableWriter.index(to, index, row, tid, live, context);
                }
            }
        }
    }

    /** How a column of the altered table gets its value from a row as it was; null gives null. */
    private @Nullable Eval value(Alteration.Source source, int column, ExprCompiler old, ExprCompiler none) {
        DataType type = to.types()[column];
        int position = source.from();
        if (position < 0) {
            Eval given = Modifier.defaultOf(to, column, none);
            boolean counted = to.columns().get(column).identity();
            return given == null || !counted ? given : (row, ignored) -> live ? given.eval(row, ignored) : 0L;
        }
        if (source.using() != null) {
            return ExprCompiler.coerce(old.compile(source.using()), type).eval();
        }
        if (!source.converted()) {
            return (row, ignored) -> row[position];
        }
        return (row, ignored) -> row[position] == null ? null : Casts.cast(row[position], type);
    }

    /**
     * The row in the new columns; null for a deleted version that cannot be converted. A deleted version takes no
     * number from a new identity column.
     */
    private Object @Nullable [] converted(Object[] old) {
        try {
            Object[] row = new Object[values.length];
            for (int i = 0; i < row.length; i++) {
                Eval value = values[i];
                row[i] = value == null ? null : value.eval(old, NO_VALUES);
            }
            rules.apply(row, NO_VALUES);
            return row;
        } catch (MimirException e) {
            if (live) {
                throw e;
            }
            return null;
        }
    }
}
