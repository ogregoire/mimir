package be.imgn.mimir.tx;

/** Reverts one physical change a transaction made. */
@FunctionalInterface
public interface Undo {

    /** Reverts the change. */
    void undo();
}
