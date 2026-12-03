package be.imgn.mimir.engine;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.Result;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.exec.Prepared;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.tx.Watch;
import org.jspecify.annotations.Nullable;

/**
 * The result of a query, whose rows are computed as they are asked for.
 *
 * <p>The result reads through the snapshot of its statement, which it keeps pinned until it is closed or exhausted,
 * also beyond the end of its transaction. A rollback in its session closes it: the rows it would go on to read may be
 * among those the rollback removes.
 */
final class StreamingResult implements Result {

    private final EngineSession session;
    private final Prepared.Cursor cursor;
    private final Runnable release;
    private final Transaction transaction;
    private final Watch watch;
    private Object @Nullable [] row;
    private boolean released;
    private boolean revoked;

    /**
     * Creates a result.
     *
     * @param session the session that executed the query and whose monitor guards the result
     * @param cursor the open execution
     * @param release gives back the snapshot, and ends the transaction if it only served this query
     */
    StreamingResult(EngineSession session, Prepared.Cursor cursor, Runnable release, Transaction transaction) {
        this.session = session;
        this.cursor = cursor;
        this.release = release;
        this.transaction = transaction;
        this.watch = transaction.watch();
    }

    @Override
    public int columnCount() {
        return cursor.names().size();
    }

    @Override
    public String columnName(int column) {
        return cursor.names().get(column);
    }

    @Override
    public DataType columnType(int column) {
        return cursor.types().get(column);
    }

    @Override
    public boolean next() {
        synchronized (session) {
            if (revoked) {
                throw new MimirException(
                        SqlState.INVALID_CURSOR_STATE, "the result was closed when its session rolled back");
            }
            boolean fetched = false;
            row = null;
            try {
                transaction.watch(watch);
                session.watching(watch);
                watch.check();
                row = released ? null : cursor.next();
                fetched = true;
            } finally {
                session.watching(Watch.NONE);
                if (!fetched) {
                    session.failedReading();
                }
                if (row == null) {
                    close();
                }
            }
            return row != null;
        }
    }

    @Override
    public @Nullable Object get(int column) {
        Object[] current = row;
        if (current == null) {
            throw new MimirException(SqlState.INVALID_CURSOR_STATE, "the result is not positioned on a row");
        }
        return current[column];
    }

    @Override
    public long updateCount() {
        return 0;
    }

    @Override
    public void close() {
        synchronized (session) {
            row = null;
            if (!released) {
                released = true;
                session.forget(this);
                try {
                    cursor.close();
                } finally {
                    release.run();
                }
            }
        }
    }

    /** Closes the result because its session rolls back; reading on fails. */
    void revoke() {
        close();
        revoked = true;
    }
}
