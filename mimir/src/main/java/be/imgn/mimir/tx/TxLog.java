package be.imgn.mimir.tx;

/** Where the ends of transactions are recorded; the write-ahead log implements it. */
public interface TxLog {

    /** A log that records nothing, for a database without one. */
    TxLog NONE = new TxLog() {
        @Override
        public void committed(long xid) {}

        @Override
        public void aborted(long xid) {}

        @Override
        public long position() {
            return 0;
        }
    };

    /**
     * Records that a transaction commits and returns once that is as durable as the database is set up to make it. Only
     * then may the transaction count as committed.
     *
     * @param xid the transaction
     */
    void committed(long xid);

    /**
     * Records that a transaction has been rolled back completely.
     *
     * @param xid the transaction
     */
    void aborted(long xid);

    /**
     * Returns the current end of the log.
     *
     * @return a position before every record written from now on
     */
    long position();
}
