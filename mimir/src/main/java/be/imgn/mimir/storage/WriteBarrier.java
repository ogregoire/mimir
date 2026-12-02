package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;

/**
 * Hook invoked by the buffer pool just before a dirty page is written to the store.
 *
 * <p>The write-ahead log implements it to make the log durable up to the page's LSN first.
 */
@FunctionalInterface
public interface WriteBarrier {

    /** A barrier that does nothing, for stores without a log. */
    WriteBarrier NONE = page -> {};

    /**
     * Called before {@code page} is written.
     *
     * @param page the content about to be written
     */
    void beforeWrite(MemorySegment page);
}
