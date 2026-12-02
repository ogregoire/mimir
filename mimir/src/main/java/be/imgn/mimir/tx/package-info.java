/**
 * Transactions: multi-versioning with {@code xmin}/{@code xmax} tuple headers, snapshots and the bookkeeping of which
 * transactions are in progress.
 *
 * <p>Nothing is logged yet, so a transaction that rolls back physically undoes its changes from an in-memory undo log.
 * Hence every transaction id that is not in progress is committed, and no commit log is needed.
 */
@NullMarked
package be.imgn.mimir.tx;

import org.jspecify.annotations.NullMarked;
