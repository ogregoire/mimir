package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;

/**
 * A growable array of fixed-size pages, the only thing the engine knows about where data lives.
 *
 * <p>Implementations must be safe for concurrent use. Pages are numbered from zero.
 */
public interface PageStore extends AutoCloseable {

    /** The size of every page in bytes. */
    int PAGE_SIZE = 8192;

    /**
     * Returns the number of pages allocated so far.
     *
     * @return the page count
     */
    long pageCount();

    /**
     * Allocates a new page at the end of the store. Its content reads as zeros until written.
     *
     * @return the id of the new page
     */
    long allocate();

    /**
     * Makes sure a page exists, extending the store up to it if needed. Pages added this way read as zeros.
     *
     * @param pageId the page that must be readable and writable afterwards
     */
    void ensure(long pageId);

    /**
     * Reads a page.
     *
     * @param pageId the page to read
     * @param target a segment of exactly {@link #PAGE_SIZE} bytes that receives the page
     */
    void read(long pageId, MemorySegment target);

    /**
     * Writes a page. The write is durable only after {@link #sync()}.
     *
     * @param pageId the page to write
     * @param source a segment of exactly {@link #PAGE_SIZE} bytes holding the page
     */
    void write(long pageId, MemorySegment source);

    /** Forces every completed write to durable storage. */
    void sync();

    /** Releases the resources held by this store. */
    @Override
    void close();
}
