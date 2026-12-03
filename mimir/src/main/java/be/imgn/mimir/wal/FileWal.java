package be.imgn.mimir.wal;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

/**
 * A log kept in a directory of segment files of equal size.
 *
 * <p>An LSN is the number of a segment times the segment size plus a position in it; segments are numbered from one. A
 * record is stored as its length (4 bytes), the CRC32C of its payload (4 bytes) and the payload, and never crosses a
 * segment: the rest of a segment that cannot hold the next record is left as zeros. Reading stops at the first record
 * whose length or checksum is wrong, which is how the end of the log is found after a crash.
 *
 * <p>Appending only copies into a buffer. Whoever needs a record on disk drains the buffer and, to make it durable,
 * forces the file, under a lock that the next ones queue on: by the time they get it their records are usually covered,
 * so concurrent commits share one force.
 */
public final class FileWal implements Wal {

    /** The segment size of a database. */
    public static final int SEGMENT_SIZE = 16 << 20;

    private static final int HEADER = 8;
    private static final int INITIAL_BUFFER = 1 << 16;
    private static final int MAX_BUFFERED = 8 << 20;
    private static final int MAX_SPARE = 1 << 20;
    private static final String SUFFIX = ".wal";

    private final Path directory;
    private final int segmentSize;
    private final Object appendLock = new Object();
    private final ReentrantLock flushLock = new ReentrantLock();
    private final Condition flushed = flushLock.newCondition();
    private boolean flushing;
    private byte[] spare = new byte[INITIAL_BUFFER];
    private final List<FileChannel> unforced = new ArrayList<>();
    private byte[] buffer = new byte[INITIAL_BUFFER];
    private int buffered;
    private long appended;
    private long first;
    private @Nullable FileChannel channel;
    private long channelSegment = -1;
    private volatile long written;
    private volatile long forced;
    private volatile @Nullable MimirException failure;

    private FileWal(Path directory, int segmentSize) {
        this.directory = directory;
        this.segmentSize = segmentSize;
    }

    /**
     * Opens the log in a directory, creating it if needed. What follows the last intact record is cut off.
     *
     * @param directory the directory of the segment files
     * @param segmentSize the size of a segment in bytes; the same value must be used every time
     * @return the log, positioned at its end
     * @throws MimirException if the directory cannot be used
     */
    public static FileWal open(Path directory, int segmentSize) {
        FileWal wal = new FileWal(directory, segmentSize);
        try {
            Files.createDirectories(directory);
            List<Long> segments = wal.segments();
            wal.first = (segments.isEmpty() ? 1 : segments.get(0)) * segmentSize;
            long end = wal.scan(wal.first, (start, stop, payload) -> {});
            wal.truncate(end, segments);
            wal.appended = end;
            wal.written = end;
            wal.forced = end;
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot open the log in " + directory, e);
        }
        return wal;
    }

    @Override
    public long append(byte[] payload) {
        int size = HEADER + payload.length;
        if (size > segmentSize) {
            throw new MimirException(SqlState.PROGRAM_LIMIT_EXCEEDED, "log record of " + size + " bytes is too large");
        }
        if (buffered > MAX_BUFFERED) {
            write(end());
        }
        CRC32C crc = new CRC32C();
        crc.update(payload);
        synchronized (appendLock) {
            requireUsable();
            int room = (int) (segmentSize - appended % segmentSize);
            if (size > room) {
                reserve(room);
                Arrays.fill(buffer, buffered, buffered + room, (byte) 0);
                buffered += room;
                appended += room;
            }
            reserve(size);
            ByteBuffer.wrap(buffer, buffered, size)
                    .putInt(payload.length)
                    .putInt((int) crc.getValue())
                    .put(payload);
            buffered += size;
            appended += size;
            return appended;
        }
    }

    @Override
    public long start(long end, int payloadLength) {
        return end - HEADER - payloadLength;
    }

    @Override
    public long end() {
        synchronized (appendLock) {
            return appended;
        }
    }

    @Override
    public void write(long lsn) {
        if (written < lsn) {
            flush(lsn, false);
        }
    }

    @Override
    public void force(long lsn) {
        if (forced < lsn) {
            flush(lsn, true);
        }
    }

    /**
     * Gets the log written, and forced if asked, up to a position. One thread flushes at a time and takes with it
     * everything appended so far; the others wait for it without queueing, wake together when it is done, and only
     * those it did not cover go on, one of them flushing for all.
     */
    private void flush(long lsn, boolean force) {
        flushLock.lock();
        try {
            while ((force ? forced : written) < lsn) {
                if (flushing) {
                    flushed.awaitUninterruptibly();
                } else {
                    flushing = true;
                    flushLock.unlock();
                    try {
                        requireUsable();
                        drain();
                        if (force) {
                            sync();
                        }
                    } catch (IOException e) {
                        throw fail(e);
                    } finally {
                        flushLock.lock();
                        flushing = false;
                        flushed.signalAll();
                    }
                }
            }
        } finally {
            flushLock.unlock();
        }
    }

    /** Waits for the thread that is flushing, if any, and keeps the others out; the caller holds the lock. */
    private void awaitTurn() {
        while (flushing) {
            flushed.awaitUninterruptibly();
        }
    }

    @Override
    public long first() {
        return first;
    }

    /**
     * Returns how far the log has been handed to the operating system.
     *
     * @return the LSN up to which records survive a crash of the process
     */
    public long written() {
        return written;
    }

    /**
     * Returns how far the log has been forced to stable storage.
     *
     * @return the LSN up to which records survive a crash of the machine
     */
    public long forced() {
        return forced;
    }

    @Override
    public void read(long from, Visitor visitor) {
        try {
            scan(from, visitor);
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot read the log in " + directory, e);
        }
    }

    @Override
    public void discardBefore(long lsn) {
        flushLock.lock();
        try {
            awaitTurn();
            long keep = Math.min(lsn, written) / segmentSize;
            for (long segment : segments()) {
                if (segment < keep) {
                    Files.deleteIfExists(file(segment));
                    first = Math.max(first, (segment + 1) * segmentSize);
                }
            }
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot remove old log segments in " + directory, e);
        } finally {
            flushLock.unlock();
        }
    }

    @Override
    public void close() {
        flushLock.lock();
        try {
            awaitTurn();
            if (failure == null) {
                drain();
                sync();
            }
            FileChannel open = channel;
            channel = null;
            if (open != null) {
                open.close();
            }
        } catch (IOException e) {
            throw fail(e);
        } finally {
            flushLock.unlock();
        }
    }

    private void requireUsable() {
        MimirException cause = failure;
        if (cause != null) {
            throw new MimirException(SqlState.IO_ERROR, "the log failed earlier: " + cause.getMessage(), cause);
        }
    }

    private MimirException fail(IOException e) {
        MimirException error = new MimirException(SqlState.IO_ERROR, "cannot write the log in " + directory, e);
        failure = error;
        return error;
    }

    /** Makes room for more bytes in the buffer; the caller holds the append lock. */
    private void reserve(int more) {
        if (buffered + more > buffer.length) {
            buffer = Arrays.copyOf(buffer, Math.max(buffer.length * 2, buffered + more));
        }
    }

    /** Writes the buffered records to their segments; the caller has the turn to flush. */
    private void drain() throws IOException {
        byte[] data;
        int length;
        long position;
        synchronized (appendLock) {
            data = buffer;
            length = buffered;
            position = appended - buffered;
            buffer = spare;
            buffered = 0;
        }
        int done = 0;
        while (done < length) {
            long at = position + done;
            int chunk = (int) Math.min(length - done, segmentSize - at % segmentSize);
            ByteBuffer bytes = ByteBuffer.wrap(data, done, chunk);
            FileChannel target = segment(at / segmentSize);
            while (bytes.hasRemaining()) {
                target.write(bytes, at % segmentSize + bytes.position() - done);
            }
            done += chunk;
        }
        spare = data.length > MAX_SPARE ? new byte[INITIAL_BUFFER] : data;
        written = position + length;
    }

    /** Returns the channel of a segment, keeping the one it replaces for the next force. */
    private FileChannel segment(long number) throws IOException {
        FileChannel current = channel;
        if (current == null || channelSegment != number) {
            if (current != null) {
                unforced.add(current);
            }
            current = FileChannel.open(
                    file(number), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            channel = current;
            channelSegment = number;
        }
        return current;
    }

    /** Forces what was written; the caller has the turn to flush. */
    private void sync() throws IOException {
        long target = written;
        for (FileChannel finished : unforced) {
            finished.force(false);
            finished.close();
        }
        unforced.clear();
        FileChannel current = channel;
        if (current != null) {
            current.force(false);
        }
        forced = target;
    }

    private Path file(long segment) {
        return directory.resolve(String.format(Locale.ROOT, "%012d%s", segment, SUFFIX));
    }

    private List<Long> segments() throws IOException {
        List<Long> numbers = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path path : files.toList()) {
                String name = path.getFileName().toString();
                if (name.endsWith(SUFFIX)) {
                    numbers.add(Long.parseLong(name.substring(0, name.length() - SUFFIX.length())));
                }
            }
        }
        numbers.sort(null);
        return numbers;
    }

    /** Visits the intact records from a position on and returns where they end. */
    private long scan(long from, Visitor visitor) throws IOException {
        long position = from;
        while (true) {
            Path path = file(position / segmentSize);
            if (!Files.exists(path)) {
                return position;
            }
            ByteBuffer content = ByteBuffer.wrap(Files.readAllBytes(path));
            long base = position - position % segmentSize;
            int offset = (int) (position - base);
            int next = record(content, offset);
            while (next > 0) {
                visitor.record(base + offset, base + next, content.slice(offset + HEADER, next - offset - HEADER));
                offset = next;
                next = record(content, offset);
            }
            boolean continues = next == 0 && Files.exists(file(position / segmentSize + 1)) && offset > 0;
            if (!continues) {
                return base + offset;
            }
            position = base + segmentSize;
        }
    }

    /**
     * Checks the record at an offset of a segment.
     *
     * @return the offset at which it ends; 0 if the rest of the segment is unused; -1 if the record is damaged
     */
    private static int record(ByteBuffer content, int offset) {
        if (content.limit() - offset < HEADER) {
            return 0;
        }
        int length = content.getInt(offset);
        if (length == 0) {
            return 0;
        }
        if (length < 0 || length > content.limit() - offset - HEADER) {
            return -1;
        }
        CRC32C crc = new CRC32C();
        crc.update(content.slice(offset + HEADER, length));
        return (int) crc.getValue() == content.getInt(offset + Integer.BYTES) ? offset + HEADER + length : -1;
    }

    /** Cuts the log off at its end: the rest of that segment and every later segment go. */
    private void truncate(long end, List<Long> segments) throws IOException {
        long last = end / segmentSize;
        for (long segment : segments) {
            if (segment > last) {
                Files.delete(file(segment));
            }
        }
        Path path = file(last);
        if (Files.exists(path) && Files.size(path) > end % segmentSize) {
            try (FileChannel tail = FileChannel.open(path, StandardOpenOption.WRITE)) {
                tail.truncate(end % segmentSize);
                tail.force(true);
            }
        }
    }
}
