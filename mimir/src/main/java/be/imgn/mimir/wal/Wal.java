package be.imgn.mimir.wal;

import be.imgn.mimir.MimirException;
import java.nio.ByteBuffer;

/**
 * An append-only log of opaque records.
 *
 * <p>A log sequence number (LSN) is a position in the log. Records are identified by the position where they start;
 * appending returns the position where the record ends, which is what must be written or forced for the record to be
 * safe. LSNs only grow, also across restarts, and zero is never a valid one.
 */
public interface Wal extends AutoCloseable {

    /**
     * Appends a record. It is only buffered until {@link #write(long)} or {@link #force(long)} covers it.
     *
     * @param payload the content of the record
     * @return the LSN at which the record ends
     * @throws MimirException if the record is too large or the log has failed
     */
    long append(byte[] payload);

    /**
     * Returns the LSN at which a record starts.
     *
     * @param end the value {@link #append(byte[])} returned for it
     * @param payloadLength the length of its payload
     * @return its start LSN
     */
    long start(long end, int payloadLength);

    /**
     * Returns the end of the log.
     *
     * @return the LSN at which the next record will start, or just before it
     */
    long end();

    /**
     * Hands everything up to an LSN to the operating system: it then survives a crash of the process, not of the
     * machine.
     *
     * @param lsn an LSN returned by {@link #append(byte[])}
     * @throws MimirException if writing fails; the log is unusable afterwards
     */
    void write(long lsn);

    /**
     * Makes everything up to an LSN durable.
     *
     * @param lsn an LSN returned by {@link #append(byte[])}
     * @throws MimirException if writing fails; the log is unusable afterwards
     */
    void force(long lsn);

    /**
     * Returns the start of the oldest record still kept.
     *
     * @return the LSN from which the whole log can be read
     */
    long first();

    /**
     * Reads the records that have been written, in order; records that are only buffered are not seen. Meant for
     * recovery, before anything is appended.
     *
     * @param from the start LSN of a record, or {@link #first()}
     * @param visitor called with every record from there on
     */
    void read(long from, Visitor visitor);

    /**
     * Forgets the records that end before an LSN, as far as that frees space.
     *
     * @param lsn the start of the oldest record still needed
     */
    void discardBefore(long lsn);

    /** Writes and forces what is buffered and closes the log. */
    @Override
    void close();

    /** Receives the records of a {@link Wal#read(long, Visitor)}. */
    @FunctionalInterface
    interface Visitor {

        /**
         * Receives one record.
         *
         * @param start the LSN at which it starts
         * @param end the LSN at which it ends
         * @param payload its content, valid during the call only
         */
        void record(long start, long end, ByteBuffer payload);
    }
}
