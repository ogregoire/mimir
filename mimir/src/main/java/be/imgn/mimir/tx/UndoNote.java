package be.imgn.mimir.tx;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.storage.BTree;
import be.imgn.mimir.storage.HeapFile;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * The notes that transactions attach to their page changes in the log.
 *
 * <p>A change a transaction makes carries a <em>forward</em> note: the transaction id and how to undo the change. The
 * page change that undoes it — in a rollback, or in recovery — carries a <em>compensation</em> note with the
 * transaction id. Undo always runs newest first, so reading the log in order, every compensation note cancels the
 * newest forward note of its transaction that is not cancelled yet. What remains for a transaction that neither
 * committed nor aborted is what recovery still has to undo.
 *
 * <p>Layout: kind (1 byte), transaction id (8), then for a forward note the encoded {@link Undo}.
 */
public final class UndoNote {

    /** The kind of a note that says how to undo the change it is attached to. */
    public static final byte FORWARD = 1;

    /** The kind of a note attached to a change that undoes an earlier one. */
    public static final byte COMPENSATION = 2;

    private static final int HEADER = 1 + Long.BYTES;
    private static final Map<Byte, BiFunction<Files, ByteBuffer, Undo>> DECODERS = Map.of(
            RemoveVersion.KIND, (files, in) -> new RemoveVersion(files.heap(in.getLong()), in.getLong()),
            ClearMark.KIND, (files, in) -> new ClearMark(files.heap(in.getLong()), in.getLong()),
            RemoveEntry.KIND, (files, in) -> new RemoveEntry(files.tree(in.getLong()), remaining(in)),
            RestoreTuple.KIND, (files, in) -> new RestoreTuple(files.heap(in.getLong()), remaining(in)));

    private UndoNote() {}

    /**
     * Builds the note of a change.
     *
     * @param xid the transaction making the change
     * @param undo the encoded undo of the change
     * @return the note
     */
    public static byte[] forward(long xid, byte[] undo) {
        return ByteBuffer.allocate(HEADER + undo.length)
                .put(FORWARD)
                .putLong(xid)
                .put(undo)
                .array();
    }

    /**
     * Builds the note of a change that undoes an earlier change.
     *
     * @param xid the transaction being undone
     * @return the note
     */
    public static byte[] compensation(long xid) {
        return ByteBuffer.allocate(HEADER).put(COMPENSATION).putLong(xid).array();
    }

    /**
     * Reads the kind of a note.
     *
     * @param note a note
     * @return {@link #FORWARD} or {@link #COMPENSATION}
     */
    public static byte kind(ByteBuffer note) {
        return note.get(note.position());
    }

    /**
     * Reads the transaction of a note.
     *
     * @param note a note
     * @return the transaction id
     */
    public static long xid(ByteBuffer note) {
        return note.getLong(note.position() + 1);
    }

    /**
     * Rebuilds the undo of a forward note.
     *
     * @param note a forward note
     * @param files finds the heaps and indexes the note names
     * @return the undo
     * @throws MimirException if the note is not understood
     */
    public static Undo undo(ByteBuffer note, Files files) {
        ByteBuffer in = note.slice(note.position() + HEADER, note.remaining() - HEADER);
        BiFunction<Files, ByteBuffer, Undo> decoder = DECODERS.get(in.get());
        if (decoder == null) {
            throw new MimirException(SqlState.DATA_CORRUPTED, "unknown undo information in the log");
        }
        return decoder.apply(files, in);
    }

    private static byte[] remaining(ByteBuffer in) {
        byte[] bytes = new byte[in.remaining()];
        in.get(bytes);
        return bytes;
    }

    /** Finds heaps and indexes by the page that identifies them, as undo information names them. */
    public interface Files {

        /**
         * Returns a heap.
         *
         * @param head its head page
         * @return the heap
         */
        HeapFile heap(long head);

        /**
         * Returns an index.
         *
         * @param root its root page
         * @return the index
         */
        BTree tree(long root);
    }
}
