package be.imgn.mimir.tx;

/** How long a transaction keeps one view of the data. */
public enum Isolation {
    /** Every statement sees what was committed when it started. */
    READ_COMMITTED,
    /** Every statement sees what was committed when the transaction's first statement started. */
    REPEATABLE_READ
}
