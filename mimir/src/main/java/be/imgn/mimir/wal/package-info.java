/**
 * The write-ahead log: an append-only sequence of records that is made durable before the pages it describes, and
 * from which a database is brought back to a consistent state after a crash.
 */
@NullMarked
package be.imgn.mimir.wal;

import org.jspecify.annotations.NullMarked;
