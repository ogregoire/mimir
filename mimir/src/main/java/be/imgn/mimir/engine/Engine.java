package be.imgn.mimir.engine;

import be.imgn.mimir.Database;
import be.imgn.mimir.DatabaseOptions;
import be.imgn.mimir.Durability;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.Session;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.exec.ExecContext;
import be.imgn.mimir.exec.Executor;
import be.imgn.mimir.exec.Outcome;
import be.imgn.mimir.exec.Prepared;
import be.imgn.mimir.sql.parse.SqlParser;
import be.imgn.mimir.storage.BufferPool;
import be.imgn.mimir.storage.FilePageStore;
import be.imgn.mimir.storage.PageStore;
import be.imgn.mimir.tx.Isolation;
import be.imgn.mimir.tx.Snapshot;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.tx.TxManager;
import be.imgn.mimir.tx.Watch;
import be.imgn.mimir.tx.WriteConflict;
import be.imgn.mimir.type.Values;
import be.imgn.mimir.wal.FileWal;
import be.imgn.mimir.wal.PageLog;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.StampedLock;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * An embedded database.
 *
 * <p>Every statement runs in a transaction of its own and reads through a snapshot, so readers and writers do not block
 * each other; writers of the same row wait for one another. Statements share the schema lock, which a statement that
 * creates or drops a table or an index takes exclusively.
 */
public final class Engine implements Database {

    /** How often a statement is run again after a concurrent update before it fails. */
    static final int MAX_RESTARTS = 1000;

    private static final String DATA_FILE = "data.mimir";
    private static final String LOG_DIRECTORY = "wal";
    private static final long CHECKPOINT_INTERVAL = 64L << 20;
    private static final int DEFAULT_FRAMES = 4096;
    private static final String SCHEMA_LOCK_TIMEOUT = "mimir.schemaLockTimeoutMillis";
    private static final long DEFAULT_TIMEOUT = 10_000;
    private static final long SHARED_ATTEMPT_MILLIS = 10;

    private final PageStore store;
    private final BufferPool pool;
    private final FileWal wal;
    private final PageLog pageLog;
    private final ReentrantLock checkpointing = new ReentrantLock();
    private volatile long checkpointed;
    private final Executor executor;
    private final StampedLock schema = new StampedLock();
    private final TxManager transactions;
    private final Set<EngineSession> sessions = ConcurrentHashMap.newKeySet();
    private final DatabaseOptions options;
    private final @Nullable LogWriter logWriter;
    private final Duration schemaLockTimeout = Duration.ofMillis(Long.getLong(SCHEMA_LOCK_TIMEOUT, DEFAULT_TIMEOUT));
    private volatile boolean closed;
    private boolean flushed;

    private Engine(PageStore store, BufferPool pool, Catalog catalog, PageLog pageLog, DatabaseOptions options) {
        this.options = options;
        this.logWriter = options.durability() == Durability.ASYNC ? LogWriter.start(pageLog.wal()) : null;
        this.wal = pageLog.wal();
        this.pageLog = pageLog;
        this.store = store;
        this.pool = pool;
        this.transactions =
                new TxManager(catalog.nextXid(), catalog::reserveXids, new LogRecords(wal, options.durability()));
        this.executor = new Executor(catalog, transactions);
    }

    /**
     * Opens or creates the database in a directory.
     *
     * @param directory the database directory
     * @param options the settings to open it with
     * @return the open database
     * @throws MimirException if the directory cannot be created or does not hold a valid database
     */
    public static Engine open(Path directory, DatabaseOptions options) {
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot create database directory " + directory, e);
        }
        return open(directory, options, DEFAULT_FRAMES, UnaryOperator.identity());
    }

    /**
     * Opens a database with a buffer pool of a given size and a wrapped page store; tests use it to simulate crashes.
     */
    static Engine open(Path directory, DatabaseOptions options, int frames, UnaryOperator<PageStore> wrap) {
        PageStore store = wrap.apply(FilePageStore.open(directory.resolve(DATA_FILE)));
        FileWal wal = null;
        boolean opened = false;
        try {
            wal = FileWal.open(directory.resolve(LOG_DIRECTORY), FileWal.SEGMENT_SIZE);
            PageLog pageLog = new PageLog(wal);
            BufferPool pool = new BufferPool(store, frames, pageLog);
            boolean replayed = Recovery.run(wal, pool, pageLog);
            Catalog catalog = Catalog.open(pool, store.pageCount());
            Engine engine = new Engine(store, pool, catalog, pageLog, options);
            if (replayed) {
                engine.checkpoint();
            }
            opened = true;
            return engine;
        } finally {
            if (!opened) {
                if (wal != null) {
                    wal.close();
                }
                store.close();
            }
        }
    }

    @Override
    public Session connect() {
        requireOpen();
        EngineSession session = new EngineSession(this);
        sessions.add(session);
        return session;
    }

    /**
     * Closes the database. Work that sessions have not committed is rolled back first, since after a reopen every
     * stored row version counts as committed.
     */
    @Override
    public void close() {
        closed = true;
        for (EngineSession session : sessions) {
            session.close();
        }
        long stamp = schema.writeLock();
        try {
            if (!flushed) {
                flushed = true;
                stopLogWriter();
                checkpoint();
                pool.close();
                wal.close();
                store.close();
            }
        } finally {
            schema.unlockWrite(stamp);
        }
    }

    void forget(EngineSession session) {
        sessions.remove(session);
    }

    TxManager transactions() {
        return transactions;
    }

    /** Takes the schema lock shared, as every statement and every writing transaction holds it. */
    long lockShared(Watch watch) {
        return lock(watch, watch.lockTimeoutNanos(), false);
    }

    /** The settings the database was opened with. */
    DatabaseOptions options() {
        return options;
    }

    void unlock(long stamp) {
        schema.unlock(stamp);
    }

    /** Vacuums the tables that are due for it; the caller holds the schema lock. */
    void maintain() {
        executor.vacuumDue();
        if (wal.end() - checkpointed > CHECKPOINT_INTERVAL) {
            checkpoint();
        }
    }

    /**
     * Writes every changed page to the store and notes in the log from where it must be replayed after a crash; older
     * log segments are then dropped. Statements keep running meanwhile. Does nothing if a checkpoint is running.
     */
    void checkpoint() {
        if (!checkpointing.tryLock()) {
            return;
        }
        try {
            long redo = pageLog.startCheckpoint();
            long analysis = Math.min(redo, transactions.oldestFirstLsn());
            pool.flush();
            long end = wal.append(LogRecords.checkpoint(redo, analysis));
            wal.force(end);
            wal.discardBefore(analysis);
            checkpointed = end;
        } finally {
            checkpointing.unlock();
        }
    }

    /** Drops the database from memory without writing anything, for tests that simulate crashes. */
    void abandon() {
        closed = true;
        flushed = true;
        sessions.clear();
        stopLogWriter();
        pool.abandon();
        wal.close();
        store.close();
    }

    private void stopLogWriter() {
        if (logWriter != null) {
            logWriter.stop();
        }
    }

    /** The log of the database, for tests that simulate crashes. */
    FileWal log() {
        return wal;
    }

    /** Parses a statement and readies it for one session. */
    Prepared prepare(String sql) {
        requireOpen();
        SqlParser.Parsed parsed = SqlParser.parseOne(sql);
        return executor.prepare(parsed.statement(), sql, parsed.parameterCount());
    }

    /** Parses a statement that returns columns of the rows it inserts, and readies it for one session. */
    Prepared prepare(String sql, List<String> returning) {
        requireOpen();
        SqlParser.Parsed parsed = SqlParser.parseOne(sql);
        return executor.prepare(parsed.statement(), sql, parsed.parameterCount(), returning);
    }

    /** Converts parameters supplied by the client to the runtime representation. */
    static Object[] normalize(@Nullable Object[] parameters) {
        Object[] values = new Object[parameters.length];
        for (int i = 0; i < values.length; i++) {
            try {
                values[i] = Values.normalize(parameters[i]);
            } catch (IllegalArgumentException e) {
                throw new MimirException(
                        SqlState.DATATYPE_MISMATCH, "parameter $" + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        return values;
    }

    /** Executes a statement outside a transaction block: it commits on its own. */
    Outcome autocommit(Prepared prepared, Object[] values, Watch watch) {
        long stamp = prepared.definesSchema() ? lockSchema(watch) : lockShared(watch);
        try {
            requireOpen();
            Outcome outcome = run(prepared, values, watch);
            maintain();
            return outcome;
        } finally {
            schema.unlock(stamp);
        }
    }

    /** Runs a statement in a transaction of its own, again whenever a concurrent update gets in its way. */
    private Outcome run(Prepared prepared, Object[] values, Watch watch) {
        for (int attempt = 0; attempt < MAX_RESTARTS; attempt++) {
            watch.check();
            Outcome outcome = attempt(prepared, values, watch);
            if (outcome != null) {
                return outcome;
            }
        }
        throw new MimirException(SqlState.SERIALIZATION_FAILURE, "could not serialize access due to concurrent update");
    }

    /** Returns null if the statement met a row changed after its snapshot was taken; it has then been undone. */
    private @Nullable Outcome attempt(Prepared prepared, Object[] values, Watch watch) {
        Transaction transaction = transactions.begin(Isolation.READ_COMMITTED);
        transaction.watch(watch);
        Snapshot snapshot = transaction.nextCommand();
        try {
            Outcome outcome = prepared.execute(new ExecContext(values, snapshot));
            transaction.commit();
            return outcome;
        } catch (WriteConflict e) {
            return null;
        } finally {
            transaction.rollback();
            transaction.release(snapshot);
        }
    }

    /**
     * Takes the schema lock exclusively. The attempts are short so that statements are never held up behind a
     * definition that itself waits for a long-running one.
     */
    private long lockSchema(Watch watch) {
        long limit = watch.lockTimeoutNanos() > 0 ? watch.lockTimeoutNanos() : schemaLockTimeout.toNanos();
        return lock(watch, limit, true);
    }

    /** Takes the schema lock in short attempts, looking at the statement's watch between them. */
    private long lock(Watch watch, long limitNanos, boolean exclusive) {
        long started = System.nanoTime();
        try {
            while (limitNanos == 0 || System.nanoTime() - started < limitNanos) {
                long stamp = exclusive
                        ? schema.tryWriteLock(1, TimeUnit.MILLISECONDS)
                        : schema.tryReadLock(SHARED_ATTEMPT_MILLIS, TimeUnit.MILLISECONDS);
                if (stamp != 0) {
                    return stamp;
                }
                watch.check();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MimirException(SqlState.QUERY_CANCELED, "interrupted while waiting for the schema lock", e);
        }
        throw new MimirException(
                SqlState.LOCK_NOT_AVAILABLE,
                exclusive
                        ? "could not lock the schema: other statements or transactions are busy"
                        : "canceling statement due to lock timeout");
    }

    void requireOpen() {
        if (closed) {
            throw new MimirException(SqlState.CONNECTION_DOES_NOT_EXIST, "the database is closed");
        }
    }
}
