package be.imgn.mimir.storage;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Records every change made to pages, before the changed pages can reach the store. The write-ahead log implements it.
 */
@FunctionalInterface
public interface PageJournal {

    /**
     * Records the changes made to one or several pages as one unit: after a crash either all of them are restored or
     * none. It is called while the frames are latched exclusively, so that the order of the records is the order of the
     * changes to each page.
     *
     * @param frames the changed frames; {@link Frame#before()} is their content before the change
     * @param note opaque information to keep with the record, or null
     * @return the log sequence number of the record, which is then stored in the pages
     */
    long log(List<Frame> frames, byte @Nullable [] note);
}
