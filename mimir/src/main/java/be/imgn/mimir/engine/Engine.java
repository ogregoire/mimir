package be.imgn.mimir.engine;

import be.imgn.mimir.Database;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.Result;
import be.imgn.mimir.Session;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.exec.ExecContext;
import be.imgn.mimir.exec.Executor;
import be.imgn.mimir.exec.Prepared;
import be.imgn.mimir.sql.parse.SqlParser;
import be.imgn.mimir.storage.BufferPool;
import be.imgn.mimir.storage.FilePageStore;
import be.imgn.mimir.storage.WriteBarrier;
import be.imgn.mimir.tx.Isolation;
import be.imgn.mimir.tx.Snapshot;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.tx.TxManager;
import be.imgn.mimir.tx.WriteConflict;
import be.imgn.mimir.type.Values;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.jspecify.annotations.Nullable;

/**
 * An embedded database.
 *
 * <p>Until transactions exist, statements are isolated by one database-wide lock: readers share it, writers hold it
 * exclusively, and every statement commits on its own.
 */
public final class Engine implements Database {

    private static final String DATA_FILE = "data.mimir";
    private static final int DEFAULT_FRAMES = 4096;

    private final FilePageStore store;
    private final BufferPool pool;
    private final Executor executor;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final TxManager transactions;
    private volatile boolean closed;

    private Engine(FilePageStore store, BufferPool pool, Catalog catalog) {
        this.store = store;
        this.pool = pool;
        this.executor = new Executor(catalog);
        this.transactions = new TxManager(catalog.nextXid(), catalog::reserveXids);
    }

    /**
     * Opens or creates the database in a directory.
     *
     * @param directory the database directory
     * @return the open database
     * @throws MimirException if the directory cannot be created or does not hold a valid database
     */
    public static Engine open(Path directory) {
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new MimirException(SqlState.IO_ERROR, "cannot create database directory " + directory, e);
        }
        FilePageStore store = FilePageStore.open(directory.resolve(DATA_FILE));
        BufferPool pool = new BufferPool(store, DEFAULT_FRAMES, WriteBarrier.NONE);
        try {
            Catalog catalog = Catalog.open(pool, store.pageCount());
            return new Engine(store, pool, catalog);
        } catch (MimirException e) {
            store.close();
            throw e;
        }
    }

    @Override
    public Session connect() {
        requireOpen();
        return new EngineSession(this);
    }

    @Override
    public void close() {
        lock.writeLock().lock();
        try {
            if (!closed) {
                closed = true;
                pool.close();
                store.close();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Parses a statement and readies it for one session. */
    Prepared prepare(String sql) {
        requireOpen();
        SqlParser.Parsed parsed = SqlParser.parseOne(sql);
        return executor.prepare(parsed.statement(), sql, parsed.parameterCount());
    }

    Result execute(Prepared prepared, @Nullable Object[] parameters) {
        Object[] values = new Object[parameters.length];
        for (int i = 0; i < values.length; i++) {
            try {
                values[i] = Values.normalize(parameters[i]);
            } catch (IllegalArgumentException e) {
                throw new MimirException(
                        SqlState.DATATYPE_MISMATCH, "parameter $" + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        Lock held = prepared.readOnly() ? lock.readLock() : lock.writeLock();
        held.lock();
        Transaction transaction = transactions.begin(Isolation.READ_COMMITTED);
        Snapshot snapshot = transaction.nextCommand();
        try {
            requireOpen();
            Result result = new MaterializedResult(prepared.execute(new ExecContext(values, snapshot)));
            transaction.commit();
            return result;
        } catch (WriteConflict e) {
            throw new MimirException(
                    SqlState.SERIALIZATION_FAILURE, "could not serialize access due to concurrent update", e);
        } finally {
            transaction.rollback();
            transaction.release(snapshot);
            held.unlock();
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new MimirException(SqlState.CONNECTION_DOES_NOT_EXIST, "the database is closed");
        }
    }
}
