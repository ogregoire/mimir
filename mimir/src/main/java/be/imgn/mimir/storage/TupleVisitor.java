package be.imgn.mimir.storage;

import java.lang.foreign.MemorySegment;

/** Receives a tuple in place, inside its page, while the page latch is held. */
@FunctionalInterface
public interface TupleVisitor {

    /**
     * Looks at or changes a tuple. The segment must not be retained after the call returns.
     *
     * @param page the page holding the tuple
     * @param offset the offset of the tuple in the page
     * @param length the length of the tuple in bytes
     */
    void visit(MemorySegment page, int offset, int length);
}
