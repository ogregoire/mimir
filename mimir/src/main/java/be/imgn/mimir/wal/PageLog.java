package be.imgn.mimir.wal;

import be.imgn.mimir.storage.BufferPool;
import be.imgn.mimir.storage.Frame;
import be.imgn.mimir.storage.Page;
import be.imgn.mimir.storage.PageJournal;
import be.imgn.mimir.storage.PageStore;
import be.imgn.mimir.storage.WriteBarrier;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Writes the changes of pages to the log, and keeps pages from being written before the log that describes them.
 *
 * <p>A page record lists, for each page, the byte ranges that changed, or the whole page if this is the first change of
 * the page since the redo position: a page is never read back from the store between a checkpoint and its first record,
 * so a page torn by a crash is always replaced as a whole. The decision and the append happen under one lock, which a
 * checkpoint takes to move the redo position.
 *
 * <p>Record payload: type {@link #PAGES} (1 byte), number of pages (2), then per page its id (8), a flag (1: whole
 * page) and either the page (8192 bytes) or the number of ranges (2) followed by offset (2), length (2) and bytes of
 * each; finally the length of the note (4) and the note.
 */
public final class PageLog implements PageJournal, WriteBarrier {

    /** The type of a record holding page changes. */
    public static final byte PAGES = 1;

    private static final int UNLOGGED_HEADER = 12;
    private static final int MERGE_GAP = 8;
    private static final int PAGE_OVERHEAD = Long.BYTES + 1 + Short.BYTES;
    private static final int RANGE_OVERHEAD = 2 * Short.BYTES;

    private final FileWal wal;
    private final Object lock = new Object();
    private long redoPosition;

    /**
     * Creates a page log.
     *
     * @param wal the log to write to
     */
    public PageLog(FileWal wal) {
        this.wal = wal;
        this.redoPosition = wal.end();
    }

    /**
     * Returns the log this page log writes to.
     *
     * @return the log
     */
    public FileWal wal() {
        return wal;
    }

    @Override
    public long log(List<Frame> frames, byte @Nullable [] note) {
        List<int[]> ranges = new ArrayList<>();
        for (Frame frame : frames) {
            ranges.add(changedRanges(frame.before(), frame.data()));
        }
        synchronized (lock) {
            return wal.append(encode(frames, ranges, note));
        }
    }

    @Override
    public void beforeWrite(MemorySegment page) {
        wal.force(Page.lsn(page));
    }

    /**
     * Starts a checkpoint: from now on the first change of every page is logged as a whole page.
     *
     * @return the redo position, from which the log must be replayed if the checkpoint completes
     */
    public long startCheckpoint() {
        synchronized (lock) {
            redoPosition = wal.end();
            return redoPosition;
        }
    }

    /**
     * Reads a page record: applies its changes to the pages that do not have them yet, and returns its note.
     *
     * @param payload the record, starting at its type byte
     * @param lsn the LSN at which the record ends, which the changed pages get
     * @param pool the buffer pool to apply the changes through, or null to only read the note
     * @return the note of the record, or null if it has none
     */
    public static @Nullable ByteBuffer redo(ByteBuffer payload, long lsn, @Nullable BufferPool pool) {
        ByteBuffer in = payload.slice(payload.position() + 1, payload.remaining() - 1);
        int pages = Short.toUnsignedInt(in.getShort());
        for (int i = 0; i < pages; i++) {
            long pageId = in.getLong();
            boolean whole = in.get() != 0;
            int length = whole ? PageStore.PAGE_SIZE : rangesLength(in);
            if (pool != null) {
                apply(pool, pageId, whole, in.slice(in.position(), length), lsn);
            }
            in.position(in.position() + length);
        }
        int noteLength = in.getInt();
        return noteLength == 0 ? null : in.slice(in.position(), noteLength);
    }

    /** Measures the ranges of a page in a record, from their count to the last byte. */
    private static int rangesLength(ByteBuffer in) {
        int position = in.position();
        int count = Short.toUnsignedInt(in.getShort(position));
        int length = Short.BYTES;
        for (int i = 0; i < count; i++) {
            length += RANGE_OVERHEAD + Short.toUnsignedInt(in.getShort(position + length + Short.BYTES));
        }
        return length;
    }

    private static void apply(BufferPool pool, long pageId, boolean whole, ByteBuffer change, long lsn) {
        Frame frame = whole ? pool.pinForOverwrite(pageId) : pool.pin(pageId);
        frame.lockExclusive();
        try {
            MemorySegment page = frame.data();
            if (whole) {
                page.copyFrom(MemorySegment.ofBuffer(change));
            } else if (Page.lsn(page) < lsn) {
                int count = Short.toUnsignedInt(change.getShort());
                for (int i = 0; i < count; i++) {
                    int offset = Short.toUnsignedInt(change.getShort());
                    int length = Short.toUnsignedInt(change.getShort());
                    MemorySegment.copy(
                            MemorySegment.ofBuffer(change.slice(change.position(), length)), 0, page, offset, length);
                    change.position(change.position() + length);
                }
            } else {
                return;
            }
            Page.lsn(page, lsn);
            frame.markDirty();
        } finally {
            frame.unlockExclusive();
            frame.unpin();
        }
    }

    /** Encodes a page record; the caller holds the lock, under which the redo position is stable. */
    private byte[] encode(List<Frame> frames, List<int[]> ranges, byte @Nullable [] note) {
        int size = 1 + Short.BYTES + Integer.BYTES + (note == null ? 0 : note.length);
        boolean[] whole = new boolean[frames.size()];
        for (int i = 0; i < whole.length; i++) {
            whole[i] = Page.lsn(frames.get(i).before()) <= redoPosition;
            size += PAGE_OVERHEAD + (whole[i] ? PageStore.PAGE_SIZE : rangesSize(ranges.get(i)));
        }
        ByteBuffer out = ByteBuffer.allocate(size);
        out.put(PAGES).putShort((short) frames.size());
        for (int i = 0; i < whole.length; i++) {
            Frame frame = frames.get(i);
            out.putLong(frame.pageId()).put((byte) (whole[i] ? 1 : 0));
            if (whole[i]) {
                out.put(frame.data().asByteBuffer());
            } else {
                putRanges(out, frame.data(), ranges.get(i));
            }
        }
        out.putInt(note == null ? 0 : note.length);
        if (note != null) {
            out.put(note);
        }
        return out.array();
    }

    private static int rangesSize(int[] ranges) {
        int size = 0;
        for (int i = 0; i < ranges.length; i += 2) {
            size += RANGE_OVERHEAD + ranges[i + 1];
        }
        return size;
    }

    private static void putRanges(ByteBuffer out, MemorySegment page, int[] ranges) {
        out.putShort((short) (ranges.length / 2));
        for (int i = 0; i < ranges.length; i += 2) {
            out.putShort((short) ranges[i]).putShort((short) ranges[i + 1]);
            out.put(page.asSlice(ranges[i], ranges[i + 1]).asByteBuffer());
        }
    }

    /**
     * Finds where two versions of a page differ, ignoring the sequence number and checksum at its start.
     *
     * @return pairs of offset and length; differences closer than a few bytes are merged
     */
    static int[] changedRanges(MemorySegment before, MemorySegment after) {
        List<Integer> found = new ArrayList<>();
        int end = PageStore.PAGE_SIZE;
        int position = UNLOGGED_HEADER;
        while (position < end) {
            long first = MemorySegment.mismatch(before, position, end, after, position, end);
            if (first < 0) {
                break;
            }
            int start = position + (int) first;
            int last = start;
            int scan = start + 1;
            while (scan < end && scan - last <= MERGE_GAP) {
                if (before.get(ValueLayout.JAVA_BYTE, scan) != after.get(ValueLayout.JAVA_BYTE, scan)) {
                    last = scan;
                }
                scan++;
            }
            found.add(start);
            found.add(last - start + 1);
            position = last + 1;
        }
        int[] ranges = new int[found.size()];
        for (int i = 0; i < ranges.length; i++) {
            ranges[i] = found.get(i);
        }
        return ranges;
    }
}
