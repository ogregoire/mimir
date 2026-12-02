package be.imgn.mimir.tx;

/**
 * Knows how to revert one physical change a transaction made, and how to describe itself in the log so that the change
 * can also be reverted after a crash.
 */
public interface Undo {

    /**
     * Reverts the change.
     *
     * @param compensation the note to journal with the page change that reverts it, telling recovery that this undo has
     *     been done
     */
    void undo(byte[] compensation);

    /**
     * Describes the undo for the log.
     *
     * @return the encoded form, which {@link UndoNote} can turn back into an undo after a crash
     */
    byte[] encode();
}
