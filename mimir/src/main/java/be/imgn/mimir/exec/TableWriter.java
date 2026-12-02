package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.storage.BTreeCursor;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.tx.RemoveEntry;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.tx.TupleHeader;
import be.imgn.mimir.tx.UndoNote;
import be.imgn.mimir.tx.Versions;
import be.imgn.mimir.type.KeyCodec;
import be.imgn.mimir.type.RowCodec;
import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Changes the rows of a table while keeping its indexes in step.
 *
 * <p>Rows are versioned: a delete marks a version, an update marks one and stores another, and every version has its
 * own entry in every index. Each change is logged with its transaction so that it can be undone.
 */
final class TableWriter {

    private static final long NO_CONFLICT = -2L;

    private TableWriter() {}

    /** Stores a new row; see {@link #insert(Table, Object[], ExecContext, Index)}. */
    static long insert(Table table, Object[] row, ExecContext context) {
        return insert(table, row, context, null);
    }

    /**
     * Stores a new row; fails with 23505 if it duplicates a unique key of a row that exists. If a transaction in
     * progress created or deleted a row with such a key, its end is awaited first.
     *
     * @param arbiter an index whose duplicates the statement handles itself for the rows it sees; a duplicate found
     *     there was therefore committed after the statement's snapshot and is reported as a write conflict
     */
    static long insert(Table table, Object[] row, ExecContext context, @Nullable Index arbiter) {
        Transaction transaction = context.transaction();
        byte[][] keys = keys(table, row);
        while (true) {
            long pending;
            table.keyLock().lock();
            try {
                pending = pendingKey(table, keys, row, context, arbiter);
                if (pending == NO_CONFLICT) {
                    return store(table, keys, row, transaction);
                }
            } finally {
                table.keyLock().unlock();
            }
            transaction.awaitEnd(pending);
        }
    }

    /** Returns the transaction whose end decides whether a key of the row is free, or throws if one is taken. */
    private static long pendingKey(
            Table table, byte[][] keys, Object[] row, ExecContext context, @Nullable Index arbiter) {
        Transaction transaction = context.transaction();
        for (int i = 0; i < keys.length; i++) {
            Index index = table.indexes().get(i);
            long outcome =
                    index.unique() && !hasNull(index, row) ? conflict(table, index, keys[i], transaction) : NO_CONFLICT;
            if (outcome == Versions.SETTLED && index == arbiter) {
                throw transaction.conflict();
            }
            if (outcome == Versions.SETTLED) {
                throw new MimirException(
                        SqlState.UNIQUE_VIOLATION,
                        "duplicate key value violates unique constraint \"" + index.name() + "\"");
            }
            if (outcome != NO_CONFLICT) {
                return outcome;
            }
        }
        return NO_CONFLICT;
    }

    private static long store(Table table, byte[][] keys, Object[] row, Transaction transaction) {
        byte[] tuple = RowCodec.encode(row, table.types(), TupleHeader.SIZE);
        long tid = Versions.insert(table.heap(), tuple, transaction);
        for (int i = 0; i < keys.length; i++) {
            Index index = table.indexes().get(i);
            byte[] entry = KeyCodec.withTid(keys[i], tid);
            byte[] note = UndoNote.forward(
                    transaction.xid(), RemoveEntry.encode(index.tree().rootPage(), entry));
            index.tree().insert(MemorySegment.ofArray(entry), tid, note);
            transaction.log(new RemoveEntry(index.tree(), entry));
        }
        return tid;
    }

    /** Deletes a row the statement sees; returns false if the statement had already deleted it. */
    static boolean delete(Table table, long tid, ExecContext context) {
        boolean deleted = Versions.delete(table.heap(), tid, context.snapshot());
        if (deleted) {
            table.addGarbage();
        }
        return deleted;
    }

    /**
     * Replaces a row the statement sees by a new version.
     *
     * @return the identifier of the new version, or -1 if the statement had already replaced or deleted the row
     */
    static long update(Table table, long tid, Object[] newRow, ExecContext context) {
        if (!delete(table, tid, context)) {
            return -1;
        }
        return insert(table, newRow, context);
    }

    /**
     * Adds an existing version to one index, as when the index is built. Only a version nobody deleted takes part in
     * the uniqueness of the index.
     */
    static void index(Table table, Index index, Object[] row, long tid, boolean live, ExecContext context) {
        byte[] key = key(table, index, row);
        boolean checked = live && index.unique() && !hasNull(index, row);
        if (checked && conflict(table, index, key, context.transaction()) != NO_CONFLICT) {
            throw new MimirException(
                    SqlState.UNIQUE_VIOLATION, "could not create unique index \"" + index.name() + "\": duplicate key");
        }
        index.tree().insert(MemorySegment.ofArray(KeyCodec.withTid(key, tid)), tid);
    }

    /** Calls a consumer with every stored version of every row of a table, whoever can see it. */
    static void scan(Table table, VersionConsumer consumer) {
        HeapCursor cursor = table.heap().cursor();
        while (cursor.next()) {
            boolean live = TupleHeader.xmax(cursor.page(), cursor.offset()) == TupleHeader.NONE;
            consumer.accept(cursor.tid(), decode(table, cursor.page(), cursor.offset(), cursor.length()), live);
        }
    }

    /** Decodes the row of a stored tuple, after its header. */
    static Object[] decode(Table table, MemorySegment page, long offset, int length) {
        return RowCodec.decode(page, offset + TupleHeader.SIZE, length - TupleHeader.SIZE, table.types());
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

    /**
     * Looks for a version with a key that exists for a writer: created by a committed transaction or by the writer, and
     * deleted by nobody.
     *
     * @return {@link Versions#SETTLED} if there is one, the id of a transaction in progress whose end decides it, or
     *     {@link #NO_CONFLICT}
     */
    private static long conflict(Table table, Index index, byte[] key, Transaction transaction) {
        MemorySegment prefix = MemorySegment.ofArray(key);
        BTreeCursor cursor = index.tree().seek(prefix);
        long[] header = new long[2];
        long[] again = new long[2];
        while (cursor.next() && hasKey(cursor, prefix)) {
            long tid = cursor.value();
            boolean stored = Versions.header(table.heap(), tid, header);
            long pending = stored ? Versions.pending(header[0], header[1], transaction) : Versions.SETTLED;
            if (pending != Versions.SETTLED) {
                return pending;
            }
            boolean stable = stored && Versions.header(table.heap(), tid, again) && Arrays.equals(header, again);
            if (stored && !stable) {
                return conflict(table, index, key, transaction);
            }
            if (stable && header[1] == TupleHeader.NONE && Arrays.equals(key, storedKey(table, index, tid))) {
                return Versions.SETTLED;
            }
        }
        return NO_CONFLICT;
    }

    /** Whether the entry under a cursor is the given key followed by a tuple identifier. */
    static boolean hasKey(BTreeCursor cursor, MemorySegment key) {
        long length = key.byteSize();
        return cursor.keyLength() == length + Long.BYTES
                && MemorySegment.mismatch(
                                cursor.page(), cursor.keyOffset(), cursor.keyOffset() + length, key, 0, length)
                        < 0;
    }

    /** The key of the version stored under an identifier, or null if there is none any more. */
    private static byte @Nullable [] storedKey(Table table, Index index, long tid) {
        byte[][] key = new byte[1][];
        table.heap()
                .read(tid, (page, offset, length) -> key[0] = key(table, index, decode(table, page, offset, length)));
        return key[0];
    }

    private static boolean hasNull(Index index, Object[] row) {
        for (int i = 0; i < index.width(); i++) {
            if (row[index.column(i)] == null) {
                return true;
            }
        }
        return false;
    }

    /** Receives the versions of a scan. */
    @FunctionalInterface
    interface VersionConsumer {

        /**
         * Receives one version.
         *
         * @param tid its tuple identifier
         * @param row its values
         * @param live whether no transaction has deleted it
         */
        void accept(long tid, Object[] row, boolean live);
    }
}
