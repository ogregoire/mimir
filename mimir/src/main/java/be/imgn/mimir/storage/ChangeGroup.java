package be.imgn.mimir.storage;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Pages that one operation changes together, such as the nodes of a B+tree split.
 *
 * <p>The frames stay latched and pinned until the group ends. {@link #commit(byte[])} journals all their changes as one
 * record and releases them; {@link #abort()} gives them back their content from before the operation.
 */
final class ChangeGroup {

    private final BufferPool pool;
    private final List<Frame> frames = new ArrayList<>();

    ChangeGroup(BufferPool pool) {
        this.pool = pool;
    }

    /** Adds a frame that is pinned, latched exclusively and not changed yet. */
    void add(Frame frame) {
        frame.keepBefore();
        frames.add(frame);
    }

    boolean isEmpty() {
        return frames.isEmpty();
    }

    /** Journals the changes of the frames as one record, then unlatches and unpins them. */
    void commit(byte @Nullable [] note) {
        List<Frame> changed = new ArrayList<>();
        for (Frame frame : frames) {
            if (frame.isModified()) {
                changed.add(frame);
            }
        }
        try {
            pool.record(changed, note);
        } finally {
            release();
        }
    }

    /** Undoes the changes of the frames, then unlatches and unpins them. */
    void abort() {
        for (Frame frame : frames) {
            frame.restore();
        }
        release();
    }

    private void release() {
        for (Frame frame : frames) {
            frame.release();
            frame.unpin();
        }
        frames.clear();
    }
}
