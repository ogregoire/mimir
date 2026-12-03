package be.imgn.mimir.engine;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.PreparedQuery;
import be.imgn.mimir.Result;
import be.imgn.mimir.Session;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.StatementKind;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.exec.ExecContext;
import be.imgn.mimir.exec.Outcome;
import be.imgn.mimir.exec.Prepared;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.tx.Isolation;
import be.imgn.mimir.tx.Snapshot;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.tx.TupleHeader;
import be.imgn.mimir.tx.Watch;
import be.imgn.mimir.tx.WriteConflict;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

/**
 * A session of an embedded database.
 *
 * <p>Outside a transaction block every statement commits on its own. {@code BEGIN} opens a block: its statements share
 * one transaction, each inside a savepoint of its own so that a failing statement leaves nothing behind. As in
 * PostgreSQL, an error makes the block fail: until it is rolled back, wholly or to a savepoint, statements are refused.
 *
 * <p>The session keeps the statements it executed most recently, by SQL text, so a repeated text is neither parsed nor,
 * for a query, planned again. The cache is the session's own because a plan serves one execution at a time.
 */
final class EngineSession implements Session {

    private static final int CACHED_STATEMENTS = 256;
    private static final float LOAD_FACTOR = 0.75f;
    private static final Map<Class<? extends Statement>, BiConsumer<EngineSession, Statement>> CONTROL = Map.of(
            Statement.Begin.class, (s, t) -> s.begin(((Statement.Begin) t).isolation()),
            Statement.Commit.class, (s, t) -> s.end(true),
            Statement.Rollback.class, (s, t) -> s.rollback(((Statement.Rollback) t).savepoint()),
            Statement.Savepoint.class, (s, t) -> s.working().savepoint(((Statement.Savepoint) t).name()),
            Statement.Release.class, (s, t) -> s.working().releaseSavepoint(((Statement.Release) t).name()),
            Statement.SetTransaction.class, (s, t) -> s.isolate(((Statement.SetTransaction) t).isolation()),
            Statement.SetOption.class, (s, t) -> s.set((Statement.SetOption) t));
    private static final Map<Statement.Isolation, Isolation> LEVELS = new EnumMap<>(Statement.Isolation.class);

    private final Engine engine;
    private final Map<String, Prepared> cache = new LinkedHashMap<>(CACHED_STATEMENTS, LOAD_FACTOR, true);
    private final Set<StreamingResult> results = new HashSet<>();
    private boolean closed;
    private @Nullable Transaction block;
    private boolean failed;
    private long stamp;
    private volatile Watch current = Watch.NONE;
    private volatile Duration lockTimeout;
    private volatile Duration statementTimeout;

    static {
        LEVELS.put(Statement.Isolation.READ_COMMITTED, Isolation.READ_COMMITTED);
        LEVELS.put(Statement.Isolation.REPEATABLE_READ, Isolation.REPEATABLE_READ);
    }

    EngineSession(Engine engine) {
        this.engine = engine;
        this.lockTimeout = engine.options().lockTimeout();
        this.statementTimeout = engine.options().statementTimeout();
    }

    @Override
    public void cancel() {
        Watch running = current;
        if (running != Watch.NONE) {
            running.cancel();
        }
    }

    @Override
    public Duration lockTimeout() {
        return lockTimeout;
    }

    @Override
    public void lockTimeout(Duration limit) {
        lockTimeout = nonNegative(limit);
    }

    @Override
    public Duration statementTimeout() {
        return statementTimeout;
    }

    @Override
    public void statementTimeout(Duration limit) {
        statementTimeout = nonNegative(limit);
    }

    private static Duration nonNegative(Duration limit) {
        if (limit.isNegative()) {
            throw new IllegalArgumentException("a timeout cannot be negative");
        }
        return limit;
    }

    private Outcome shown(String name) {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {Settings.show(this, name)});
        return new Outcome(List.of(name), List.of(DataType.of(TypeKind.TEXT)), rows, 0);
    }

    private void set(Statement.SetOption option) {
        Settings.set(this, engine, option.name(), option.value());
    }

    /** Makes a watch the one a cancel request reaches, while its statement runs or its result is read. */
    void watching(Watch watch) {
        current = watch;
    }

    @Override
    public synchronized Result execute(String sql, @Nullable Object... parameters) {
        return run(prepared(sql), parameters);
    }

    @Override
    public synchronized PreparedQuery prepare(String sql) {
        return new Handle(prepared(sql));
    }

    @Override
    public synchronized PreparedQuery prepare(String sql, List<String> returning) {
        requireOpen();
        boolean parsed = false;
        try {
            Handle handle = new Handle(engine.prepare(sql, returning));
            parsed = true;
            return handle;
        } finally {
            failed |= !parsed && block != null;
        }
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            cache.clear();
            end(false);
            revokeResults();
            engine.forget(this);
        }
    }

    private synchronized Result run(Prepared prepared, @Nullable Object[] parameters) {
        requireOpen();
        boolean done = false;
        try {
            Object[] values = Engine.normalize(parameters);
            Statement statement = prepared.statement();
            BiConsumer<EngineSession, Statement> control = CONTROL.get(statement.getClass());
            Transaction transaction = block;
            Result result;
            Watch watch = control != null ? Watch.NONE : new Watch(statementTimeout, lockTimeout);
            current = watch;
            if (statement instanceof Statement.Show show) {
                result = new MaterializedResult(shown(show.name()));
            } else if (control != null) {
                control.accept(this, statement);
                result = new MaterializedResult(Outcome.count(0));
            } else if (transaction == null) {
                result = prepared.isQuery()
                        ? query(prepared, values, watch)
                        : new MaterializedResult(engine.autocommit(prepared, values, watch));
            } else {
                result = inBlock(transaction, prepared, values, watch);
            }
            done = true;
            return result;
        } finally {
            current = Watch.NONE;
            failed |= !done && block != null;
        }
    }

    private Prepared prepared(String sql) {
        requireOpen();
        Prepared prepared = cache.get(sql);
        if (prepared == null) {
            boolean parsed = false;
            try {
                prepared = engine.prepare(sql);
                parsed = true;
            } finally {
                failed |= !parsed && block != null;
            }
            cache.put(sql, prepared);
            if (cache.size() > CACHED_STATEMENTS) {
                Iterator<String> eldest = cache.keySet().iterator();
                eldest.next();
                eldest.remove();
            }
        }
        return prepared;
    }

    private void requireOpen() {
        if (closed) {
            throw new MimirException(SqlState.CONNECTION_DOES_NOT_EXIST, "the session is closed");
        }
    }

    // ---------------------------------------------------------------- transaction blocks

    private void begin(Statement.@Nullable Isolation isolation) {
        if (block == null) {
            engine.requireOpen();
            block = engine.transactions().begin(level(isolation));
        }
    }

    private static Isolation level(Statement.@Nullable Isolation isolation) {
        Isolation level = isolation == null ? Isolation.READ_COMMITTED : LEVELS.get(isolation);
        if (level == null) {
            throw new MimirException(
                    SqlState.FEATURE_NOT_SUPPORTED, "isolation level " + isolation + " is not supported");
        }
        return level;
    }

    /** {@code SET TRANSACTION}: only the first statement of a block may choose its isolation level. */
    private void isolate(Statement.Isolation isolation) {
        Transaction transaction = working();
        if (transaction.command() > 0) {
            throw new MimirException(
                    SqlState.ACTIVE_SQL_TRANSACTION, "SET TRANSACTION ISOLATION LEVEL must be called before any query");
        }
        Isolation level = level(isolation);
        transaction.rollback();
        block = engine.transactions().begin(level);
    }

    /** The transaction of the block, which must exist and not have failed. */
    private Transaction working() {
        Transaction transaction = block;
        if (transaction == null) {
            throw new MimirException(
                    SqlState.NO_ACTIVE_SQL_TRANSACTION, "this statement can only be used in a transaction block");
        }
        requireNotFailed();
        return transaction;
    }

    private void requireNotFailed() {
        if (failed) {
            throw new MimirException(
                    SqlState.IN_FAILED_SQL_TRANSACTION,
                    "current transaction is aborted, commands ignored until end of transaction block");
        }
    }

    private void rollback(@Nullable String savepoint) {
        Transaction transaction = block;
        if (savepoint == null) {
            end(false);
        } else if (transaction == null) {
            throw new MimirException(
                    SqlState.NO_ACTIVE_SQL_TRANSACTION, "ROLLBACK TO SAVEPOINT can only be used in transaction blocks");
        } else {
            revokeResults();
            transaction.rollbackTo(savepoint);
            failed = false;
        }
    }

    /** Ends the block, if there is one: commits it if asked to and it has not failed, else rolls it back. */
    private void end(boolean commit) {
        Transaction transaction = block;
        if (transaction == null) {
            return;
        }
        try {
            if (commit && !failed) {
                transaction.commit();
                if (stamp != 0) {
                    engine.maintain();
                }
            } else {
                revokeResults();
                transaction.rollback();
            }
        } finally {
            block = null;
            failed = false;
            unlock();
        }
    }

    private void unlock() {
        if (stamp != 0) {
            engine.unlock(stamp);
            stamp = 0;
        }
    }

    /** Runs a statement of a block. The schema lock is kept from the block's first write to its end. */
    private Result inBlock(Transaction transaction, Prepared prepared, Object[] values, Watch watch) {
        requireNotFailed();
        if (prepared.definesSchema()) {
            throw new MimirException(
                    SqlState.FEATURE_NOT_SUPPORTED,
                    "tables and indexes cannot be created or dropped inside a transaction block");
        }
        if (prepared.statement() instanceof Statement.Vacuum) {
            throw new MimirException(SqlState.ACTIVE_SQL_TRANSACTION, "VACUUM cannot run inside a transaction block");
        }
        transaction.watch(watch);
        if (stamp == 0) {
            stamp = engine.lockShared(watch);
        }
        try {
            engine.requireOpen();
            return prepared.isQuery()
                    ? open(transaction, prepared, values, false)
                    : new MaterializedResult(statement(transaction, prepared, values));
        } finally {
            if (transaction.xid() == TupleHeader.NONE) {
                unlock();
            }
        }
    }

    /** Runs a query outside a block in a transaction that ends when its result is closed. */
    private Result query(Prepared prepared, Object[] values, Watch watch) {
        long shared = engine.lockShared(watch);
        try {
            engine.requireOpen();
            Transaction transaction = engine.transactions().begin(Isolation.READ_COMMITTED);
            transaction.watch(watch);
            return open(transaction, prepared, values, true);
        } finally {
            engine.unlock(shared);
        }
    }

    /** Starts a query and returns the result that reads its rows through the snapshot of this command. */
    private Result open(Transaction transaction, Prepared prepared, Object[] values, boolean own) {
        Snapshot snapshot = transaction.nextCommand();
        engine.transactions().pin(snapshot);
        Runnable release = () -> {
            engine.transactions().unpin(snapshot);
            transaction.release(snapshot);
            if (own) {
                transaction.commit();
            }
        };
        boolean opened = false;
        try {
            StreamingResult result =
                    new StreamingResult(this, prepared.open(new ExecContext(values, snapshot)), release, transaction);
            results.add(result);
            opened = true;
            return result;
        } finally {
            if (!opened) {
                release.run();
            }
        }
    }

    void forget(StreamingResult result) {
        results.remove(result);
    }

    /** Called when reading a result failed: an error makes the block fail, as one in a statement does. */
    void failedReading() {
        failed |= block != null;
    }

    /** Closes the results still open: a rollback may remove rows they would read. */
    private void revokeResults() {
        for (StreamingResult result : List.copyOf(results)) {
            result.revoke();
        }
    }

    /** Runs a statement inside a savepoint, again whenever a concurrent update gets in its way. */
    private static Outcome statement(Transaction transaction, Prepared prepared, Object[] values) {
        for (int attempt = 0; attempt < Engine.MAX_RESTARTS; attempt++) {
            transaction.watch().check();
            int mark = transaction.mark();
            Snapshot snapshot = transaction.nextCommand();
            boolean done = false;
            try {
                Outcome outcome = prepared.execute(new ExecContext(values, snapshot));
                done = true;
                return outcome;
            } catch (WriteConflict e) {
                done = false;
            } finally {
                if (!done) {
                    transaction.undoTo(mark);
                }
                transaction.release(snapshot);
            }
        }
        throw new MimirException(SqlState.SERIALIZATION_FAILURE, "could not serialize access due to concurrent update");
    }

    /** A prepared statement handed to the client. */
    private final class Handle implements PreparedQuery {
        private final Prepared prepared;
        private boolean released;

        Handle(Prepared prepared) {
            this.prepared = prepared;
        }

        @Override
        public int parameterCount() {
            return prepared.parameterCount();
        }

        @Override
        public StatementKind kind() {
            return prepared.kind();
        }

        @Override
        public Result execute(@Nullable Object... parameters) {
            if (released) {
                requireOpen();
                throw new MimirException(SqlState.INVALID_SQL_STATEMENT_NAME, "the prepared statement is closed");
            }
            return run(prepared, parameters);
        }

        @Override
        public void close() {
            released = true;
        }
    }
}
