package be.imgn.mimir.tx;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/**
 * One transaction: its identity, its view of the data and the log from which its changes can be undone.
 *
 * <p>A transaction is driven by one session and so by one thread at a time; other threads only read its id and wait for
 * its end.
 */
public final class Transaction {

    private final TxManager manager;
    private final Isolation isolation;
    private final List<Undo> undo = new ArrayList<>();
    private final List<Savepoint> savepoints = new ArrayList<>();
    private final CountDownLatch end = new CountDownLatch(1);
    private volatile long xid = TupleHeader.NONE;
    private int command;
    private long firstLsn;
    private boolean ended;
    private @Nullable Snapshot kept;
    private @Nullable Transaction waitingFor;
    private Watch watch = Watch.NONE;

    Transaction(TxManager manager, Isolation isolation) {
        this.manager = manager;
        this.isolation = isolation;
    }

    /**
     * Returns the transaction id.
     *
     * @return the id, or {@link TupleHeader#NONE} as long as the transaction has written nothing
     */
    public long xid() {
        return xid;
    }

    /**
     * Returns the transaction id to stamp on a change, assigning one first if needed.
     *
     * @return the id, never {@link TupleHeader#NONE}
     */
    public long writeXid() {
        long current = xid;
        if (current == TupleHeader.NONE) {
            current = manager.assign(this);
        }
        return current;
    }

    /**
     * Returns the isolation level.
     *
     * @return the level the transaction was begun with
     */
    public Isolation isolation() {
        return isolation;
    }

    /**
     * Returns the number of the command being executed.
     *
     * @return the command number, from one
     */
    public int command() {
        return command;
    }

    /**
     * Starts the next command and returns the snapshot its statement reads with: a fresh one under READ COMMITTED, the
     * transaction's first one otherwise. The snapshot keeps old row versions from being vacuumed until
     * {@link #release(Snapshot)}.
     *
     * @return the snapshot of the new command
     */
    public Snapshot nextCommand() {
        command++;
        if (isolation == Isolation.READ_COMMITTED) {
            return manager.snapshot(this, command);
        }
        Snapshot base = kept;
        if (base == null) {
            base = manager.snapshot(this, command);
            kept = base;
        }
        return base.at(command);
    }

    /**
     * Gives back a snapshot obtained from {@link #nextCommand()}.
     *
     * @param snapshot the snapshot the statement is done with
     */
    public void release(Snapshot snapshot) {
        if (isolation == Isolation.READ_COMMITTED) {
            manager.unpin(snapshot);
        }
    }

    /**
     * Records how to revert a change just made.
     *
     * @param change the reverting action
     */
    public void log(Undo change) {
        undo.add(change);
    }

    /**
     * Returns a position in the undo log to roll back to later.
     *
     * @return the current length of the log
     */
    public int mark() {
        return undo.size();
    }

    /**
     * Reverts every change made since a mark, newest first.
     *
     * @param mark a value returned by {@link #mark()}
     */
    public void undoTo(int mark) {
        for (int i = undo.size() - 1; i >= mark; i--) {
            undo.remove(i).undo(UndoNote.compensation(xid));
        }
    }

    /**
     * Defines a savepoint at the current position.
     *
     * @param name the savepoint name; an earlier savepoint of the same name is shadowed
     */
    public void savepoint(String name) {
        savepoints.add(new Savepoint(name, undo.size()));
    }

    /**
     * Reverts the changes made since a savepoint and forgets the savepoints defined after it.
     *
     * @param name the savepoint name
     * @throws MimirException with SQLSTATE 3B001 if there is no such savepoint
     */
    public void rollbackTo(String name) {
        int index = find(name);
        undoTo(savepoints.get(index).mark());
        savepoints.subList(index + 1, savepoints.size()).clear();
    }

    /**
     * Forgets a savepoint and those defined after it, keeping their changes.
     *
     * @param name the savepoint name
     * @throws MimirException with SQLSTATE 3B001 if there is no such savepoint
     */
    public void releaseSavepoint(String name) {
        savepoints.subList(find(name), savepoints.size()).clear();
    }

    /**
     * Makes the changes of the transaction visible to snapshots taken from now on, and ends it. If the commit cannot be
     * recorded in the log the transaction stays in progress.
     */
    public void commit() {
        finish(true);
    }

    /**
     * Reverts every change of the transaction and ends it. If reverting fails the transaction stays in progress for
     * good, so that its remaining changes are never taken for committed.
     */
    public void rollback() {
        if (!ended) {
            undoTo(0);
        }
        finish(false);
    }

    /**
     * Tells whether another transaction is in progress.
     *
     * @param other a transaction id found in a tuple header
     * @return {@code true} if it is in progress, {@code false} if it has committed
     */
    public boolean inProgress(long other) {
        return manager.inProgress(other);
    }

    /**
     * Counts the writing transactions that have ended; see {@link TxManager#endings()}.
     *
     * @return the count
     */
    public long endings() {
        return manager.endings();
    }

    /**
     * Waits until another transaction has ended.
     *
     * @param other the id of the transaction to wait for
     * @throws MimirException with SQLSTATE 40P01 if waiting would be a deadlock
     */
    public void awaitEnd(long other) {
        manager.awaitEnd(this, other);
    }

    /** Blocks until the transaction has ended or some time has passed; returns whether it has ended. */
    boolean ended(long millis) throws InterruptedException {
        return end.await(millis, TimeUnit.MILLISECONDS);
    }

    /**
     * Returns the limits of the statement the transaction is running.
     *
     * @return the watch, {@link Watch#NONE} when nothing limits the work
     */
    public Watch watch() {
        return watch;
    }

    /**
     * Sets the limits of the statement the transaction runs next.
     *
     * @param limits the watch of the statement
     */
    public void watch(Watch limits) {
        watch = limits;
    }

    /**
     * Returns the transaction id below which deleted row versions are seen by nobody any more.
     *
     * @return the vacuum horizon
     */
    public long horizon() {
        return manager.horizon();
    }

    /**
     * Returns what to throw when the transaction meets a row that another transaction changed and committed after the
     * snapshot in use was taken.
     *
     * @return a {@link WriteConflict} under READ COMMITTED, where the statement is run again; otherwise a
     *     {@link MimirException} with SQLSTATE 40001
     */
    public RuntimeException conflict() {
        if (isolation == Isolation.READ_COMMITTED) {
            return new WriteConflict();
        }
        return new MimirException(
                SqlState.SERIALIZATION_FAILURE, "could not serialize access due to concurrent update");
    }

    @Nullable
    Transaction waitingFor() {
        return waitingFor;
    }

    void waitingFor(@Nullable Transaction other) {
        waitingFor = other;
    }

    void assigned(long id, long logPosition) {
        firstLsn = logPosition;
        xid = id;
    }

    /** The end of the log when the transaction got its id: none of its records is older. */
    long firstLsn() {
        return firstLsn;
    }

    private void finish(boolean committed) {
        if (ended) {
            return;
        }
        manager.record(this, committed);
        ended = true;
        undo.clear();
        savepoints.clear();
        Snapshot base = kept;
        kept = null;
        if (base != null) {
            manager.unpin(base);
        }
        manager.end(this);
        end.countDown();
    }

    private int find(String name) {
        for (int i = savepoints.size() - 1; i >= 0; i--) {
            if (savepoints.get(i).name().equals(name)) {
                return i;
            }
        }
        throw new MimirException(SqlState.INVALID_SAVEPOINT_SPECIFICATION, "savepoint \"" + name + "\" does not exist");
    }

    private record Savepoint(String name, int mark) {}
}
