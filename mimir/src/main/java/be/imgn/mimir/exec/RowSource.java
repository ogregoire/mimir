package be.imgn.mimir.exec;

/** An operator that reads stored rows and can tell where the last one it returned lives. */
interface RowSource extends Operator {

    /** The tuple identifier of the row last returned by {@link #next()}. */
    long tid();
}
