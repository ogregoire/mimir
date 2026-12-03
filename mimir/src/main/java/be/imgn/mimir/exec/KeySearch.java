package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.storage.BTreeCursor;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.tx.TupleHeader;
import be.imgn.mimir.tx.Versions;
import be.imgn.mimir.type.KeyCodec;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Finds the rows with a key that exist for a writer, as unique and foreign keys need: among every stored version,
 * whoever can see it, those created by a committed transaction or by the writer and deleted by nobody. A version that a
 * transaction in progress created or deleted decides nothing until that transaction ends.
 */
final class KeySearch {

    /** Returned by {@link #find} when no version has the key. */
    static final long NONE = -2L;

    /** Says that a version changed while it was being judged, so that the search must start again. */
    private static final long CHANGED = -3L;

    /** Says that no version has the key, but that some entries or versions were passed over on the way. */
    private static final long PASSED_OVER = -4L;

    private static final int CHECK_MASK = 0x3FF;

    private KeySearch() {}

    /**
     * Looks in an index for a version with exactly a key that exists for a writer.
     *
     * <p>The index is read from a copy and the versions after it. A row rewritten by a transaction that commits in
     * between shows its old version as deleted while its new one is not in the copy, so an answer of "none" that passed
     * over anything counts only if no transaction ended meanwhile; else the search is made again.
     *
     * @return {@link Versions#SETTLED} if there is one, the id of a transaction in progress whose end decides it, or
     *     {@link #NONE}
     */
    static long find(Table table, Index index, byte[] key, Transaction transaction) {
        while (true) {
            long endings = transaction.endings();
            long found = findOnce(table, index, key, transaction);
            if (found != CHANGED && (found != PASSED_OVER || transaction.endings() == endings)) {
                return found == PASSED_OVER ? NONE : found;
            }
        }
    }

    /** One reading of the index: as {@link #find}, or {@link #PASSED_OVER} for "none, having skipped versions". */
    private static long findOnce(Table table, Index index, byte[] key, Transaction transaction) {
        MemorySegment prefix = MemorySegment.ofArray(key);
        BTreeCursor cursor = index.tree().seek(prefix, prefix);
        boolean passedOver = false;
        while (cursor.next() && TableWriter.hasKey(cursor, prefix)) {
            long verdict = judge(table, index, key, cursor.value(), transaction);
            if (verdict != PASSED_OVER) {
                return verdict;
            }
            passedOver = true;
        }
        return passedOver ? PASSED_OVER : NONE;
    }

    /**
     * Judges the version an index entry leads to: {@link Versions#SETTLED} if it has the key and exists for the writer,
     * the transaction in progress it depends on, {@link #CHANGED} if it changed while it was read, or
     * {@link #PASSED_OVER} if it is not such a row: deleted, gone, or another row by now.
     */
    private static long judge(Table table, Index index, byte[] key, long tid, Transaction transaction) {
        long[] header = new long[2];
        long[] again = new long[2];
        boolean stored = Versions.header(table.heap(), tid, header);
        long pending = stored ? Versions.pending(header[0], header[1], transaction) : Versions.SETTLED;
        if (pending != Versions.SETTLED) {
            return pending;
        }
        boolean stable = stored && Versions.header(table.heap(), tid, again) && Arrays.equals(header, again);
        if (stored && !stable) {
            return CHANGED;
        }
        boolean exists = stable && header[1] == TupleHeader.NONE && Arrays.equals(key, storedKey(table, index, tid));
        return exists ? Versions.SETTLED : PASSED_OVER;
    }

    /** Tells whether a row with a key exists for a writer, after waiting for the transactions that decide it. */
    static boolean exists(Table table, Index index, byte[] key, Transaction transaction) {
        long found = find(table, index, key, transaction);
        while (found != NONE && found != Versions.SETTLED) {
            transaction.awaitEnd(found);
            found = find(table, index, key, transaction);
        }
        return found == Versions.SETTLED;
    }

    /**
     * Returns the rows of a table that exist for a writer and hold given values in given columns, after waiting for the
     * transactions that decide it. An index that starts with the columns is used if the table has one; otherwise every
     * version of the table is read.
     *
     * @param table the table to search
     * @param columns the columns to compare
     * @param values the value wanted in each of them, none null
     */
    static List<Row> rows(Table table, int[] columns, Object[] values, Transaction transaction) {
        byte[] wanted = encode(table, columns, values);
        Index index = leading(table, columns);
        Found found = new Found();
        while (true) {
            long endings = transaction.endings();
            found.rows.clear();
            found.passedOver = false;
            long pending = index != null
                    ? byIndex(table, index, columns, values, wanted, found, transaction)
                    : byHeap(table, columns, wanted, found, transaction);
            if (pending == Versions.SETTLED && (!found.passedOver || transaction.endings() == endings)) {
                return found.rows;
            }
            if (pending != Versions.SETTLED && pending != CHANGED) {
                transaction.awaitEnd(pending);
            }
        }
    }

    /** The key of a row's values in some columns, comparable byte for byte whatever index holds them. */
    static byte[] encode(Table table, int[] columns, @Nullable Object[] values) {
        DataType[] types = new DataType[columns.length];
        for (int i = 0; i < columns.length; i++) {
            types[i] = table.types()[columns[i]];
        }
        return KeyCodec.encode(values, columns.length, types, new boolean[columns.length]);
    }

    /** The values a row holds in some columns. */
    static @Nullable Object[] values(Object[] row, int[] columns) {
        Object[] values = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            values[i] = row[columns[i]];
        }
        return values;
    }

    private static long byIndex(
            Table table, Index index, int[] columns, Object[] values, byte[] wanted, Found found, Transaction tx) {
        int width = columns.length;
        Object[] ordered = new Object[width];
        DataType[] types = new DataType[width];
        boolean[] descending = new boolean[width];
        for (int i = 0; i < width; i++) {
            for (int j = 0; j < width; j++) {
                if (columns[j] == index.column(i)) {
                    ordered[i] = values[j];
                }
            }
            types[i] = table.types()[index.column(i)];
            descending[i] = index.descending(i);
        }
        MemorySegment prefix = MemorySegment.ofArray(KeyCodec.encode(ordered, width, types, descending));
        BTreeCursor cursor = index.tree().seek(prefix, prefix);
        Version version = new Version();
        while (cursor.next() && startsWith(cursor, prefix)) {
            long tid = cursor.value();
            boolean stored =
                    table.heap().read(tid, (page, offset, length) -> version.read(table, page, offset, length));
            int before = found.rows.size();
            long pending = stored ? version.judge(tid, table, columns, wanted, found, tx) : Versions.SETTLED;
            if (pending != Versions.SETTLED) {
                return pending;
            }
            found.passedOver |= found.rows.size() == before;
        }
        return Versions.SETTLED;
    }

    private static long byHeap(Table table, int[] columns, byte[] wanted, Found found, Transaction tx) {
        HeapCursor cursor = table.heap().cursor();
        Version version = new Version();
        int read = 0;
        while (cursor.next()) {
            if ((++read & CHECK_MASK) == 0) {
                tx.watch().check();
            }
            version.read(table, cursor.page(), cursor.offset(), cursor.length());
            long pending = version.judge(cursor.tid(), table, columns, wanted, found, tx);
            if (pending != Versions.SETTLED) {
                return pending;
            }
        }
        return Versions.SETTLED;
    }

    /** An index whose first key columns are the given columns, in any order, or null. */
    private static @Nullable Index leading(Table table, int[] columns) {
        for (Index index : table.indexes()) {
            boolean usable = index.width() >= columns.length;
            for (int i = 0; usable && i < columns.length; i++) {
                int column = index.column(i);
                usable = Arrays.stream(columns).anyMatch(each -> each == column);
            }
            if (usable) {
                return index;
            }
        }
        return null;
    }

    private static boolean startsWith(BTreeCursor cursor, MemorySegment prefix) {
        long length = prefix.byteSize();
        return cursor.keyLength() >= length
                && MemorySegment.mismatch(
                                cursor.page(), cursor.keyOffset(), cursor.keyOffset() + length, prefix, 0, length)
                        < 0;
    }

    /** The key of the version stored under an identifier, or null if there is none any more. */
    private static byte @Nullable [] storedKey(Table table, Index index, long tid) {
        byte[][] key = new byte[1][];
        table.heap()
                .read(
                        tid,
                        (page, offset, length) -> key[0] =
                                TableWriter.key(table, index, TableWriter.decode(table, page, offset, length)));
        return key[0];
    }

    /** A row found. */
    static final class Row {
        private final long tid;
        private final long creator;
        private final Object[] values;

        Row(long tid, long creator, Object[] values) {
            this.tid = tid;
            this.creator = creator;
            this.values = values;
        }

        /** The transaction that created its version. */
        long creator() {
            return creator;
        }

        /** The identifier of its version. */
        long tid() {
            return tid;
        }

        /** Its values. */
        Object[] values() {
            return values;
        }
    }

    /** What a search for rows has gathered, and whether it passed over a version that might have been replaced. */
    private static final class Found {
        private final List<Row> rows = new ArrayList<>();
        private boolean passedOver;
    }

    /** A stored version, read in one go so that its header and its values belong together. */
    private static final class Version {
        private long xmin;
        private long xmax;
        private Object[] values = new Object[0];

        void read(Table table, MemorySegment page, long offset, int length) {
            xmin = TupleHeader.xmin(page, offset);
            xmax = TupleHeader.xmax(page, offset);
            values = TableWriter.decode(table, page, offset, length);
        }

        /**
         * Adds the version to the rows if it has the key and exists; returns the transaction it depends on.
         *
         * <p>A transaction that is no longer in progress has committed only if its mark is still there: one that rolls
         * back removes its versions and clears its marks before it ends. So the header is read again once the
         * transactions it names are known to have ended, and a version that changed meanwhile is judged anew.
         */
        long judge(long tid, Table table, int[] columns, byte[] wanted, Found found, Transaction transaction) {
            @Nullable Object[] key = KeySearch.values(values, columns);
            if (Arrays.asList(key).contains(null) || !Arrays.equals(wanted, encode(table, columns, key))) {
                return Versions.SETTLED;
            }
            long pending = Versions.pending(xmin, xmax, transaction);
            if (pending != Versions.SETTLED) {
                return pending;
            }
            long[] now = new long[2];
            if (!Versions.header(table.heap(), tid, now) || now[0] != xmin || now[1] != xmax) {
                return CHANGED;
            }
            found.passedOver |= xmax != TupleHeader.NONE;
            if (xmax == TupleHeader.NONE) {
                found.rows.add(new Row(tid, xmin, values));
            }
            return Versions.SETTLED;
        }
    }
}
