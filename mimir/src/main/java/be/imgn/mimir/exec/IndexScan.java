package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.storage.BTreeCursor;
import be.imgn.mimir.tx.Snapshot;
import be.imgn.mimir.type.KeyCodec;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Reads the rows whose index key starts with given values, optionally bounded on the next key column.
 *
 * <p>The scan may return more rows than the condition it was built from selects (bounds are inclusive, and values are
 * converted to the column type), so the condition is always applied again above it.
 */
final class IndexScan implements RowSource {

    private static final int BYTE_MASK = 0xFF;

    private final Table table;
    private final Index index;
    private final Eval[] prefix;
    private final @Nullable Eval from;
    private final @Nullable Eval to;
    private final DataType[] types;
    private final boolean[] descending;
    private @Nullable BTreeCursor cursor;
    private byte[] stop = new byte[0];
    private long tid = -1;
    private Object @Nullable [] row;
    private @Nullable Snapshot snapshot;
    private @Nullable ExecContext running;

    /**
     * Creates a scan.
     *
     * @param table the table to read
     * @param index the index to follow
     * @param prefix the values the leading key columns must equal
     * @param from where to start on the key column after the prefix, in key order, or null
     * @param to where to stop on that column, in key order, or null
     */
    IndexScan(Table table, Index index, Eval[] prefix, @Nullable Eval from, @Nullable Eval to) {
        this.table = table;
        this.index = index;
        this.prefix = prefix;
        this.from = from;
        this.to = to;
        int width = Math.min(prefix.length + 1, index.width());
        types = new DataType[width];
        descending = new boolean[width];
        for (int i = 0; i < width; i++) {
            types[i] = table.types()[index.column(i)];
            descending[i] = index.descending(i);
        }
    }

    @Override
    public void open(ExecContext context) {
        Object[] params = context.params();
        snapshot = context.snapshot();
        running = context;
        cursor = null;
        Object[] values = new Object[prefix.length + 1];
        for (int i = 0; i < prefix.length; i++) {
            values[i] = prefix[i].eval(values, params);
            if (values[i] == null) {
                return;
            }
        }
        byte[] start = bound(values, from, params);
        byte[] end = bound(values, to, params);
        if (start == null || end == null) {
            return;
        }
        stop = end;
        cursor = index.tree().seek(MemorySegment.ofArray(start));
    }

    @Override
    public Object @Nullable [] next() {
        BTreeCursor scan = cursor;
        ExecContext context = running;
        while (scan != null && context != null && scan.next()) {
            context.check();
            if (pastStop(scan)) {
                cursor = null;
                return null;
            }
            tid = scan.value();
            Object[] found = visible(tid);
            if (found != null && matches(scan, found)) {
                return found;
            }
        }
        return null;
    }

    @Override
    public void close() {
        cursor = null;
        row = null;
        snapshot = null;
    }

    @Override
    public long tid() {
        return tid;
    }

    @Override
    public void explain(StringBuilder out, int depth) {
        String range = from != null || to != null ? " and a range" : "";
        out.append("  ".repeat(depth))
                .append("Index Scan using ")
                .append(index.name())
                .append(" on ")
                .append(table.name())
                .append(" (")
                .append(prefix.length)
                .append(" key columns")
                .append(range)
                .append(")\n");
    }

    /** Reads the version under an identifier if the snapshot sees it. */
    private Object @Nullable [] visible(long version) {
        Snapshot view = snapshot;
        row = null;
        table.heap().read(version, (page, offset, length) -> {
            if (view != null && view.sees(page, offset)) {
                row = TableWriter.decode(table, page, offset, length);
            }
        });
        return row;
    }

    /** Whether a row still has the key of its index entry: the slot may have been given to another row since. */
    private boolean matches(BTreeCursor scan, Object[] found) {
        return TableWriter.hasKey(scan, MemorySegment.ofArray(TableWriter.key(table, index, found)));
    }

    /** Encodes the prefix, extended by a bound when there is one; null if the bound is null. */
    private byte @Nullable [] bound(Object[] values, @Nullable Eval bound, Object[] params) {
        if (bound == null) {
            return KeyCodec.encode(values, prefix.length, types, descending);
        }
        Object value = bound.eval(values, params);
        if (value == null) {
            return null;
        }
        Object[] extended = Arrays.copyOf(values, values.length);
        extended[prefix.length] = value;
        return KeyCodec.encode(extended, prefix.length + 1, types, descending);
    }

    /** Whether the current entry sorts after every key that starts with the stop bytes. */
    private boolean pastStop(BTreeCursor scan) {
        MemorySegment page = scan.page();
        long offset = scan.keyOffset();
        int length = Math.min(scan.keyLength(), stop.length);
        long mismatch = MemorySegment.mismatch(page, offset, offset + length, MemorySegment.ofArray(stop), 0, length);
        if (mismatch < 0) {
            return false;
        }
        int entry = page.get(ValueLayout.JAVA_BYTE, offset + mismatch) & BYTE_MASK;
        return entry > (stop[(int) mismatch] & BYTE_MASK);
    }
}
