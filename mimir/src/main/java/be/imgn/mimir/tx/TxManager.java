package be.imgn.mimir.tx;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.TreeMap;

/**
 * Knows which transactions are in progress, takes snapshots and lets transactions wait for one another.
 *
 * <p>A transaction id that has been handed out and is not in progress is committed: transactions that roll back undo
 * their changes before they end. One lock makes these steps atomic with respect to each other: handing out an id and
 * marking it in progress, taking a snapshot and pinning it, ending a transaction, and computing the vacuum horizon.
 */
public final class TxManager {

    /** The first transaction id of a new database. */
    public static final long FIRST_XID = 1L;

    private static final long RESERVED_AT_ONCE = 4096;
    private static final long WAIT_SLICE_MILLIS = 10;

    private final Object lock = new Object();
    private long endings;
    private final TreeMap<Long, Transaction> active = new TreeMap<>();
    private final IdentityHashMap<Snapshot, Integer> pins = new IdentityHashMap<>();
    private final XidReservation reservation;
    private final TxLog log;
    private long next;
    private long reserved;

    /**
     * Creates a manager.
     *
     * @param next the first transaction id to hand out; every lower id counts as committed
     * @param reservation records ahead of use which ids may have been handed out
     * @param log records the ends of transactions
     */
    public TxManager(long next, XidReservation reservation, TxLog log) {
        this.next = next;
        this.reserved = next;
        this.reservation = reservation;
        this.log = log;
    }

    /**
     * Begins a transaction. It gets an id only when it first writes.
     *
     * @param isolation its isolation level
     * @return the new transaction
     */
    public Transaction begin(Isolation isolation) {
        return new Transaction(this, isolation);
    }

    /**
     * Returns the next transaction id to be handed out.
     *
     * @return an id above every id in use
     */
    public long nextXid() {
        synchronized (lock) {
            return next;
        }
    }

    /**
     * Tells whether a transaction is in progress.
     *
     * @param xid a transaction id found in a tuple header
     * @return {@code true} if it is in progress, {@code false} if it has committed
     */
    public boolean inProgress(long xid) {
        synchronized (lock) {
            return active.containsKey(xid);
        }
    }

    /**
     * Returns the transactions that have written and not ended.
     *
     * @return the transactions in progress, oldest first
     */
    public List<Transaction> inProgress() {
        synchronized (lock) {
            return new ArrayList<>(active.values());
        }
    }

    /**
     * Returns the id below which every transaction had ended for every snapshot in use and for every future one. A
     * version deleted by a transaction below it is seen by nobody any more.
     *
     * @return the vacuum horizon
     */
    public long horizon() {
        synchronized (lock) {
            long horizon = active.isEmpty() ? next : active.firstKey();
            for (Snapshot snapshot : pins.keySet()) {
                horizon = Math.min(horizon, snapshot.horizon());
            }
            return horizon;
        }
    }

    /**
     * Keeps the versions a snapshot sees from being vacuumed, in addition to earlier pins of the same snapshot.
     *
     * @param snapshot the snapshot in use
     */
    public void pin(Snapshot snapshot) {
        synchronized (lock) {
            pins.merge(snapshot, 1, Integer::sum);
        }
    }

    /**
     * Undoes one {@link #pin(Snapshot)}.
     *
     * @param snapshot the snapshot no longer in use
     */
    public void unpin(Snapshot snapshot) {
        synchronized (lock) {
            pins.computeIfPresent(snapshot, (key, count) -> count > 1 ? count - 1 : null);
        }
    }

    /**
     * Blocks a transaction until another one has ended.
     *
     * @param waiter the transaction that waits
     * @param xid the id of the transaction it waits for; returns at once if that one is not in progress
     * @throws MimirException with SQLSTATE 40P01 if waiting would close a cycle of transactions waiting for each other,
     *     55P03 if the wait lasts longer than the waiter's lock timeout, or 57014 if the waiter's statement is
     *     cancelled or times out, or the thread is interrupted
     */
    public void awaitEnd(Transaction waiter, long xid) {
        Transaction target;
        synchronized (lock) {
            target = active.get(xid);
            for (Transaction other = target; other != null; other = other.waitingFor()) {
                if (other == waiter) {
                    throw new MimirException(SqlState.DEADLOCK_DETECTED, "deadlock detected");
                }
            }
            waiter.waitingFor(target);
        }
        if (target == null) {
            return;
        }
        Watch watch = waiter.watch();
        long started = System.nanoTime();
        try {
            while (!target.ended(WAIT_SLICE_MILLIS)) {
                watch.check();
                if (watch.lockTimeoutNanos() > 0 && System.nanoTime() - started >= watch.lockTimeoutNanos()) {
                    throw new MimirException(SqlState.LOCK_NOT_AVAILABLE, "canceling statement due to lock timeout");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MimirException(SqlState.QUERY_CANCELED, "interrupted while waiting for a transaction", e);
        } finally {
            synchronized (lock) {
                waiter.waitingFor(null);
            }
        }
    }

    /** Takes and pins a snapshot of the transactions in progress now. */
    Snapshot snapshot(Transaction owner, int command) {
        synchronized (lock) {
            long[] running = new long[active.size()];
            int i = 0;
            for (long xid : active.keySet()) {
                running[i++] = xid;
            }
            Snapshot snapshot = new Snapshot(next, running, owner, command);
            pins.put(snapshot, 1);
            return snapshot;
        }
    }

    long assign(Transaction transaction) {
        synchronized (lock) {
            if (next >= reserved) {
                reserved = next + RESERVED_AT_ONCE;
                reservation.reserve(reserved);
            }
            long xid = next++;
            active.put(xid, transaction);
            transaction.assigned(xid, log.position());
            return xid;
        }
    }

    /** Records the end of a transaction that has written; a commit returns when it is durable. */
    void record(Transaction transaction, boolean committed) {
        long xid = transaction.xid();
        if (xid == TupleHeader.NONE) {
            return;
        }
        if (committed) {
            log.committed(xid);
        } else {
            log.aborted(xid);
        }
    }

    /**
     * Returns the log position before which no transaction in progress has written a record.
     *
     * @return the oldest first position among the transactions in progress, or {@link Long#MAX_VALUE} if none
     */
    public long oldestFirstLsn() {
        synchronized (lock) {
            long oldest = Long.MAX_VALUE;
            for (Transaction transaction : active.values()) {
                oldest = Math.min(oldest, transaction.firstLsn());
            }
            return oldest;
        }
    }

    void end(Transaction transaction) {
        synchronized (lock) {
            if (active.remove(transaction.xid()) != null) {
                endings++;
            }
        }
    }

    /**
     * Counts the transactions that have written and ended, by commit or by rollback. If the count is the same before
     * and after reading several versions, no transaction's outcome changed in between: every version then seen as
     * deleted by a transaction not in progress had been deleted for good before the reading began.
     *
     * @return the number of writing transactions ended so far
     */
    public long endings() {
        synchronized (lock) {
            return endings;
        }
    }
}
