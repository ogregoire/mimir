package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.storage.BTreeCursor;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.type.KeyCodec;
import be.imgn.mimir.type.RowCodec;
import java.lang.foreign.MemorySegment;
import java.util.function.BiConsumer;

/** Changes the rows of a table while keeping its indexes in step. */
final class TableWriter {

    private TableWriter() {}

    /** Stores a row; fails with 23505 if it duplicates a unique key. */
    static long insert(Table table, Object[] row) {
        byte[][] keys = keys(table, row);
        for (int i = 0; i < keys.length; i++) {
            checkUnique(table.indexes().get(i), keys[i], row);
        }
        long tid = table.heap().insert(MemorySegment.ofArray(RowCodec.encode(row, table.types(), 0)));
        for (int i = 0; i < keys.length; i++) {
            addEntry(table.indexes().get(i), keys[i], tid);
        }
        return tid;
    }

    static void delete(Table table, long tid, Object[] row) {
        byte[][] keys = keys(table, row);
        for (int i = 0; i < keys.length; i++) {
            removeEntry(table.indexes().get(i), keys[i], tid);
        }
        table.heap().delete(tid);
    }

    /** Replaces a row and returns its new identifier; if it duplicates a unique key the old row is left untouched. */
    static long update(Table table, long tid, Object[] oldRow, Object[] newRow) {
        byte[][] oldKeys = keys(table, oldRow);
        byte[][] newKeys = keys(table, newRow);
        for (int i = 0; i < oldKeys.length; i++) {
            removeEntry(table.indexes().get(i), oldKeys[i], tid);
        }
        try {
            for (int i = 0; i < newKeys.length; i++) {
                checkUnique(table.indexes().get(i), newKeys[i], newRow);
            }
        } catch (MimirException e) {
            for (int i = 0; i < oldKeys.length; i++) {
                addEntry(table.indexes().get(i), oldKeys[i], tid);
            }
            throw e;
        }
        table.heap().delete(tid);
        long newTid = table.heap().insert(MemorySegment.ofArray(RowCodec.encode(newRow, table.types(), 0)));
        for (int i = 0; i < newKeys.length; i++) {
            addEntry(table.indexes().get(i), newKeys[i], newTid);
        }
        return newTid;
    }

    /** Adds an existing row to one index, as when the index is built. */
    static void index(Table table, Index index, Object[] row, long tid) {
        byte[] key = key(table, index, row);
        checkUnique(index, key, row);
        addEntry(index, key, tid);
    }

    /** Calls a consumer with the identifier and content of every row of a table. */
    static void scan(Table table, BiConsumer<Long, Object[]> consumer) {
        HeapCursor cursor = table.heap().cursor();
        while (cursor.next()) {
            consumer.accept(
                    cursor.tid(), RowCodec.decode(cursor.page(), cursor.offset(), cursor.length(), table.types()));
        }
    }

    /** The encoded key of a row for an index, without the tuple identifier. */
    static byte[] key(Table table, Index index, Object[] row) {
        int width = index.width();
        Object[] values = new Object[width];
        DataType[] types = new DataType[width];
        boolean[] descending = new boolean[width];
        for (int i = 0; i < width; i++) {
            values[i] = row[index.column(i)];
            types[i] = table.types()[index.column(i)];
            descending[i] = index.descending(i);
        }
        return KeyCodec.encode(values, width, types, descending);
    }

    private static byte[][] keys(Table table, Object[] row) {
        byte[][] keys = new byte[table.indexes().size()][];
        for (int i = 0; i < keys.length; i++) {
            keys[i] = key(table, table.indexes().get(i), row);
        }
        return keys;
    }

    private static void checkUnique(Index index, byte[] key, Object[] row) {
        if (!index.unique() || hasNull(index, row)) {
            return;
        }
        MemorySegment prefix = MemorySegment.ofArray(key);
        BTreeCursor cursor = index.tree().seek(prefix);
        if (cursor.next()
                && cursor.keyLength() == key.length + Long.BYTES
                && MemorySegment.mismatch(
                                cursor.page(),
                                cursor.keyOffset(),
                                cursor.keyOffset() + key.length,
                                prefix,
                                0,
                                key.length)
                        < 0) {
            throw new MimirException(
                    SqlState.UNIQUE_VIOLATION,
                    "duplicate key value violates unique constraint \"" + index.name() + "\"");
        }
    }

    private static boolean hasNull(Index index, Object[] row) {
        for (int i = 0; i < index.width(); i++) {
            if (row[index.column(i)] == null) {
                return true;
            }
        }
        return false;
    }

    private static void addEntry(Index index, byte[] key, long tid) {
        index.tree().insert(MemorySegment.ofArray(KeyCodec.withTid(key, tid)), tid);
    }

    private static void removeEntry(Index index, byte[] key, long tid) {
        index.tree().delete(MemorySegment.ofArray(KeyCodec.withTid(key, tid)));
    }
}
