package be.imgn.mimir.storage;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicLong;

/** A {@link PageStore} backed by a single file accessed with positional I/O. */
public final class FilePageStore implements PageStore {

    private final Path path;
    private final FileChannel channel;
    private final AtomicLong pageCount;

    private FilePageStore(Path path, FileChannel channel, long pageCount) {
        this.path = path;
        this.channel = channel;
        this.pageCount = new AtomicLong(pageCount);
    }

    /**
     * Opens the page file at {@code path}, creating it if it does not exist.
     *
     * @param path the file holding the pages
     * @return the opened store
     * @throws MimirException if the file cannot be opened or is not a whole number of pages
     */
    public static FilePageStore open(Path path) {
        try {
            FileChannel channel = FileChannel.open(
                    path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            if (!lock(channel)) {
                channel.close();
                throw new MimirException(
                        SqlState.OBJECT_IN_USE, "page file " + path + " is in use by another database instance");
            }
            long size = channel.size();
            return new FilePageStore(path, channel, size / PAGE_SIZE);
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot open page file " + path, e);
        }
    }

    /**
     * Takes the exclusive lock that keeps a file from being opened twice, in this process or another. It is held until
     * the channel is closed.
     */
    private static boolean lock(FileChannel channel) throws IOException {
        try {
            return channel.tryLock() != null;
        } catch (OverlappingFileLockException e) {
            return false;
        }
    }

    @Override
    public long pageCount() {
        return pageCount.get();
    }

    @Override
    public long allocate() {
        return pageCount.getAndIncrement();
    }

    @Override
    public void ensure(long pageId) {
        pageCount.accumulateAndGet(pageId + 1, Math::max);
    }

    @Override
    public void read(long pageId, MemorySegment target) {
        checkPage(pageId, target);
        ByteBuffer buffer = target.asByteBuffer();
        long position = pageId * PAGE_SIZE;
        try {
            while (buffer.hasRemaining()) {
                int n = channel.read(buffer, position + buffer.position());
                if (n < 0) {
                    break;
                }
            }
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot read page " + pageId + " of " + path, e);
        }
        if (buffer.hasRemaining()) {
            target.asSlice(buffer.position()).fill((byte) 0);
        }
    }

    @Override
    public void write(long pageId, MemorySegment source) {
        checkPage(pageId, source);
        ByteBuffer buffer = source.asByteBuffer();
        long position = pageId * PAGE_SIZE;
        try {
            while (buffer.hasRemaining()) {
                channel.write(buffer, position + buffer.position());
            }
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot write page " + pageId + " of " + path, e);
        }
    }

    @Override
    public void sync() {
        try {
            channel.force(true);
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot sync " + path, e);
        }
    }

    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot close " + path, e);
        }
    }

    private void checkPage(long pageId, MemorySegment segment) {
        if (pageId < 0 || pageId >= pageCount.get()) {
            throw new IllegalArgumentException("page " + pageId + " is outside 0.." + (pageCount.get() - 1));
        }
        if (segment.byteSize() != PAGE_SIZE) {
            throw new IllegalArgumentException("segment must be exactly one page, was " + segment.byteSize());
        }
    }
}
