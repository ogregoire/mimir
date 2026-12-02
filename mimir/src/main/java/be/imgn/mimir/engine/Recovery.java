package be.imgn.mimir.engine;

import be.imgn.mimir.storage.BTree;
import be.imgn.mimir.storage.BufferPool;
import be.imgn.mimir.storage.HeapFile;
import be.imgn.mimir.storage.PageJournal;
import be.imgn.mimir.tx.UndoNote;
import be.imgn.mimir.wal.PageLog;
import be.imgn.mimir.wal.Wal;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * Brings the pages of a database to a consistent state from its log, when it is opened.
 *
 * <ol>
 *   <li>The last checkpoint record says where to start: from its redo position page changes are replayed, from its
 *       analysis position the notes of transactions are read. Without a checkpoint both are the start of the log.
 *   <li>Redo: every page record from the redo position is applied to the pages that do not have it yet; a record
 *       holding a whole page replaces the page without reading it.
 *   <li>Analysis, in the same pass: forward notes are stacked per transaction, a compensation note takes the newest one
 *       off, and a commit or abort record forgets the transaction.
 *   <li>Undo: what is left belongs to transactions that neither committed nor finished rolling back. Their changes are
 *       undone newest first, each step logged with a compensation note like at run time, and an abort record closes
 *       each. A crash during this step is recovered from the same way.
 * </ol>
 *
 * <p>Afterwards every transaction id found in the pages is committed again.
 */
final class Recovery implements UndoNote.Files {

    private final Wal wal;
    private final BufferPool pool;
    private final Map<Long, Deque<byte[]>> unfinished = new HashMap<>();
    private final Map<Long, HeapFile> heaps = new HashMap<>();
    private final Map<Long, BTree> trees = new HashMap<>();
    private long redoPosition;
    private long analysisPosition;
    private boolean replayed;

    private Recovery(Wal wal, BufferPool pool) {
        this.wal = wal;
        this.pool = pool;
        this.redoPosition = wal.first();
        this.analysisPosition = wal.first();
    }

    /**
     * Recovers a database.
     *
     * @param wal its log, just opened
     * @param pool its buffer pool, not journaling yet
     * @param journal the journal to switch on for the undo step and from then on
     * @return whether the log held anything to replay or undo
     */
    static boolean run(Wal wal, BufferPool pool, PageJournal journal) {
        Recovery recovery = new Recovery(wal, pool);
        wal.read(wal.first(), recovery::findCheckpoint);
        wal.read(Math.min(recovery.redoPosition, recovery.analysisPosition), recovery::replay);
        pool.journal(journal);
        recovery.undo();
        return recovery.replayed;
    }

    @Override
    public HeapFile heap(long head) {
        return heaps.computeIfAbsent(head, id -> HeapFile.open(pool, id));
    }

    @Override
    public BTree tree(long root) {
        return trees.computeIfAbsent(root, id -> BTree.open(pool, id));
    }

    private void findCheckpoint(long start, long end, ByteBuffer payload) {
        int at = payload.position();
        if (payload.get(at) == LogRecords.CHECKPOINT) {
            redoPosition = payload.getLong(at + 1);
            analysisPosition = payload.getLong(at + 1 + Long.BYTES);
        }
    }

    private void replay(long start, long end, ByteBuffer payload) {
        int at = payload.position();
        byte type = payload.get(at);
        if (type == PageLog.PAGES) {
            boolean apply = start >= redoPosition;
            replayed |= apply;
            ByteBuffer note = PageLog.redo(payload, end, apply ? pool : null);
            if (note != null && start >= analysisPosition) {
                analyse(note);
            }
        } else if (type == LogRecords.COMMIT || type == LogRecords.ABORT) {
            unfinished.remove(payload.getLong(at + 1));
        }
    }

    private void analyse(ByteBuffer note) {
        Deque<byte[]> changes = unfinished.computeIfAbsent(UndoNote.xid(note), xid -> new ArrayDeque<>());
        if (UndoNote.kind(note) == UndoNote.FORWARD) {
            byte[] copy = new byte[note.remaining()];
            note.get(note.position(), copy);
            changes.push(copy);
        } else {
            changes.poll();
        }
    }

    private void undo() {
        for (Map.Entry<Long, Deque<byte[]>> loser : unfinished.entrySet()) {
            long xid = loser.getKey();
            for (byte[] note = loser.getValue().poll();
                    note != null;
                    note = loser.getValue().poll()) {
                UndoNote.undo(ByteBuffer.wrap(note), this).undo(UndoNote.compensation(xid));
            }
            wal.append(LogRecords.record(LogRecords.ABORT, xid));
            replayed = true;
        }
    }
}
