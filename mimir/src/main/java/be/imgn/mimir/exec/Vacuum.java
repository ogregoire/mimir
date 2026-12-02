package be.imgn.mimir.exec;

import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.storage.Tid;
import be.imgn.mimir.tx.TupleHeader;
import be.imgn.mimir.tx.TxManager;
import be.imgn.mimir.type.KeyCodec;
import java.lang.foreign.MemorySegment;

/**
 * Removes the row versions nobody can see any more: those deleted or replaced by a transaction that had committed
 * before every snapshot in use was taken.
 *
 * <p>The horizon is read before the table is scanned. Every transaction below it had then ended, so a version it marks
 * is deleted for good: no writer touches it again and no snapshot sees it. Its index entries go first, then the tuple,
 * whose page is noted for reuse. Scans that still hold a copy of an index leaf may follow a removed entry to a slot
 * that holds another row by now, which is why they check the key of what they fetch.
 */
final class Vacuum {

    private Vacuum() {}

    /**
     * Vacuums a table unless another vacuum of it is running.
     *
     * @return the number of versions removed
     */
    static long run(Table table, TxManager transactions) {
        if (!table.vacuumLock().tryLock()) {
            return 0;
        }
        try {
            long horizon = transactions.horizon();
            long removed = 0;
            long kept = 0;
            HeapCursor cursor = table.heap().cursor();
            while (cursor.next()) {
                long xmax = TupleHeader.xmax(cursor.page(), cursor.offset());
                if (xmax == TupleHeader.NONE || xmax >= horizon) {
                    kept++;
                } else {
                    remove(table, cursor);
                    removed++;
                }
            }
            table.vacuumed(kept);
            return removed;
        } finally {
            table.vacuumLock().unlock();
        }
    }

    private static void remove(Table table, HeapCursor cursor) {
        long tid = cursor.tid();
        Object[] row = TableWriter.decode(table, cursor.page(), cursor.offset(), cursor.length());
        for (Index index : table.indexes()) {
            byte[] entry = KeyCodec.withTid(TableWriter.key(table, index, row), tid);
            index.tree().delete(MemorySegment.ofArray(entry));
        }
        table.heap().delete(tid);
        table.heap().reclaimed(Tid.page(tid));
    }
}
