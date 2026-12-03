package be.imgn.mimir.jdbc;

import be.imgn.mimir.Database;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.PreparedQuery;
import be.imgn.mimir.Result;
import be.imgn.mimir.Session;
import be.imgn.mimir.StatementKind;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransactionRollbackException;
import java.sql.SQLWarning;
import java.sql.Savepoint;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executor;
import org.jspecify.annotations.Nullable;

/**
 * A JDBC connection: one engine session, plus the bookkeeping that turns JDBC's transaction model into the engine's.
 *
 * <p>With autocommit on, statements go to the session as they are and commit on their own. With autocommit off the
 * connection sends {@code BEGIN} before the first statement after a commit or rollback, so a transaction only starts
 * when there is work. Tables and indexes cannot be created or dropped inside an engine transaction, nor can
 * {@code VACUUM} run there: such a statement first commits the open transaction and then runs on its own. After an
 * error the engine refuses further statements in the transaction; the connection remembers that, and {@link #commit()}
 * then rolls back and reports it instead of pretending to have committed.
 */
final class MimirConnection extends UnsupportedConnection {

    private static final String TRANSACTION_FAILED = "40000";
    private static final String NO_TRANSACTION = "25P01";
    private static final Map<Integer, String> ISOLATION_SQL = Map.of(
            Connection.TRANSACTION_READ_UNCOMMITTED, "READ COMMITTED",
            Connection.TRANSACTION_READ_COMMITTED, "READ COMMITTED",
            Connection.TRANSACTION_REPEATABLE_READ, "REPEATABLE READ");

    private final Session session;
    private final String url;
    private final Runnable release;
    private final Set<MimirStatement> statements = new HashSet<>();
    private boolean closed;
    private boolean autoCommit = true;
    private boolean inTransaction;
    private boolean failed;
    private boolean readOnly;
    private int isolation = Connection.TRANSACTION_READ_COMMITTED;
    private int savepoints;

    private MimirConnection(Session session, String url, Runnable release) {
        this.session = session;
        this.url = url;
        this.release = release;
    }

    /** Connects to the database a URL names, opening it if this is its first connection. */
    static MimirConnection open(String url, @Nullable Properties properties) throws SQLException {
        JdbcUrl parsed = JdbcUrl.parse(url, properties);
        Databases.Shared shared = Databases.acquire(parsed.directory(), parsed.durability());
        try {
            Session session = shared.database().connect();
            session.lockTimeout(parsed.lockTimeout());
            session.statementTimeout(parsed.statementTimeout());
            return new MimirConnection(session, url, () -> Databases.release(shared));
        } catch (MimirException e) {
            Databases.release(shared);
            throw Errors.translate(e);
        }
    }

    /** Connects to a database the caller opened and will close. */
    static MimirConnection over(Database database, String url) throws SQLException {
        try {
            return new MimirConnection(database.connect(), url, () -> {});
        } catch (MimirException e) {
            throw Errors.translate(e);
        }
    }

    String url() {
        return url;
    }

    // ---------------------------------------------------------------- running statements

    /** Parses a statement; a failure inside a transaction makes the transaction fail, as in the engine. */
    PreparedQuery prepare(String sql, @Nullable List<String> returning) throws SQLException {
        requireOpen();
        try {
            return returning == null ? session.prepare(sql) : session.prepare(sql, returning);
        } catch (MimirException e) {
            failed |= inTransaction;
            throw Errors.translate(e);
        }
    }

    /** Starts or ends a transaction as a statement and the autocommit mode require; returns its control, if any. */
    private @Nullable TransactionControl around(StatementKind kind, String sql) throws SQLException {
        TransactionControl control = kind == StatementKind.TRANSACTION ? TransactionControl.of(sql) : null;
        boolean alone = kind == StatementKind.DEFINITION || TransactionControl.isVacuum(kind, sql);
        if (alone && inTransaction) {
            end(true);
        } else if (!alone && !autoCommit && !inTransaction && (control == null || control.needsTransaction())) {
            begin();
        }
        return control;
    }

    /**
     * Executes a prepared statement, first starting or ending a transaction as its kind and the autocommit mode
     * require.
     */
    Result execute(PreparedQuery prepared, String sql, @Nullable Object[] parameters, int timeoutSeconds)
            throws SQLException {
        requireOpen();
        TransactionControl control = around(prepared.kind(), sql);
        Duration usual = session.statementTimeout();
        try {
            session.statementTimeout(timeoutSeconds > 0 ? Duration.ofSeconds(timeoutSeconds) : usual);
            Result result = prepared.execute(parameters);
            if (control != null) {
                inTransaction = control.after(inTransaction);
                failed &= control.keepsFailure();
            }
            return result;
        } catch (MimirException e) {
            failed |= inTransaction;
            throw Errors.translate(e);
        } finally {
            session.statementTimeout(usual);
        }
    }

    /** Asks the statement the connection is running, if any, to stop; callable from any thread. */
    void cancel() {
        session.cancel();
    }

    /** Called when reading a result failed: inside a transaction that is as fatal as a failing statement. */
    void readFailed() {
        failed |= inTransaction;
    }

    private void begin() throws SQLException {
        send("BEGIN ISOLATION LEVEL " + ISOLATION_SQL.get(isolation));
        inTransaction = true;
        failed = false;
    }

    /** Ends the transaction; a commit of a failed transaction rolls back and says so. */
    private void end(boolean commit) throws SQLException {
        boolean lost = commit && failed;
        try {
            send(commit && !failed ? "COMMIT" : "ROLLBACK");
        } finally {
            inTransaction = false;
            failed = false;
        }
        if (lost) {
            throw new SQLTransactionRollbackException(
                    "the transaction was rolled back because one of its statements had failed", TRANSACTION_FAILED);
        }
    }

    private void send(String sql) throws SQLException {
        try {
            session.execute(sql).close();
        } catch (MimirException e) {
            throw Errors.translate(e);
        }
    }

    void requireOpen() throws SQLException {
        if (closed) {
            throw Errors.closed("connection");
        }
    }

    void forget(MimirStatement statement) {
        statements.remove(statement);
    }

    private <S extends MimirStatement> S track(S statement) {
        statements.add(statement);
        return statement;
    }

    // ---------------------------------------------------------------- statements

    @Override
    public Statement createStatement() throws SQLException {
        requireOpen();
        return track(new MimirStatement(this));
    }

    @Override
    public Statement createStatement(int type, int concurrency) throws SQLException {
        requireForwardReadOnly(type, concurrency);
        return createStatement();
    }

    @Override
    public Statement createStatement(int type, int concurrency, int holdability) throws SQLException {
        return createStatement(type, concurrency);
    }

    @Override
    public PreparedStatement prepareStatement(String sql) throws SQLException {
        return track(new MimirPreparedStatement(this, sql, null));
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
        List<String> returning = autoGeneratedKeys == Statement.RETURN_GENERATED_KEYS ? List.of() : null;
        return track(new MimirPreparedStatement(this, sql, returning));
    }

    @Override
    public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException {
        return track(new MimirPreparedStatement(this, sql, List.of(columnNames)));
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int type, int concurrency) throws SQLException {
        requireForwardReadOnly(type, concurrency);
        return prepareStatement(sql);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int type, int concurrency, int holdability)
            throws SQLException {
        return prepareStatement(sql, type, concurrency);
    }

    private static void requireForwardReadOnly(int type, int concurrency) throws SQLException {
        if (type != ResultSet.TYPE_FORWARD_ONLY || concurrency != ResultSet.CONCUR_READ_ONLY) {
            throw Errors.unsupported("a scrollable or updatable result set");
        }
    }

    @Override
    public String nativeSQL(String sql) {
        return sql;
    }

    // ---------------------------------------------------------------- transactions

    @Override
    public void setAutoCommit(boolean enabled) throws SQLException {
        requireOpen();
        if (enabled && !autoCommit && inTransaction) {
            end(true);
        }
        autoCommit = enabled;
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        requireOpen();
        return autoCommit;
    }

    @Override
    public void commit() throws SQLException {
        requireManual("commit");
        if (inTransaction) {
            end(true);
        }
    }

    @Override
    public void rollback() throws SQLException {
        requireManual("roll back");
        if (inTransaction) {
            end(false);
        }
    }

    @Override
    public void rollback(Savepoint savepoint) throws SQLException {
        requireManual("roll back to a savepoint");
        send("ROLLBACK TO SAVEPOINT " + own(savepoint).sqlName());
        failed = false;
    }

    private void requireManual(String action) throws SQLException {
        requireOpen();
        if (autoCommit) {
            throw new SQLException("cannot " + action + " while autocommit is on", NO_TRANSACTION);
        }
    }

    @Override
    public void setTransactionIsolation(int level) throws SQLException {
        requireOpen();
        if (!ISOLATION_SQL.containsKey(level)) {
            throw Errors.unsupported("transaction isolation level " + level);
        }
        if (inTransaction) {
            throw new SQLException("the isolation level cannot change inside a transaction", "25001");
        }
        isolation = level;
    }

    @Override
    public int getTransactionIsolation() throws SQLException {
        requireOpen();
        return isolation;
    }

    @Override
    public Savepoint setSavepoint() throws SQLException {
        return setSavepoint("mimir_savepoint_" + ++savepoints);
    }

    @Override
    public Savepoint setSavepoint(String name) throws SQLException {
        requireManual("set a savepoint");
        if (!inTransaction) {
            begin();
        }
        MimirSavepoint savepoint = new MimirSavepoint(name);
        send("SAVEPOINT " + savepoint.sqlName());
        return savepoint;
    }

    @Override
    public void releaseSavepoint(Savepoint savepoint) throws SQLException {
        requireManual("release a savepoint");
        try {
            send("RELEASE SAVEPOINT " + own(savepoint).sqlName());
        } catch (SQLException e) {
            failed |= inTransaction;
            throw e;
        }
    }

    private static MimirSavepoint own(Savepoint savepoint) throws SQLException {
        if (savepoint instanceof MimirSavepoint mine) {
            return mine;
        }
        throw new SQLException("the savepoint was not created by this driver", "3B001");
    }

    @Override
    public void setHoldability(int holdability) throws SQLException {
        requireOpen();
    }

    @Override
    public int getHoldability() throws SQLException {
        requireOpen();
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    // ---------------------------------------------------------------- state and settings

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        try {
            for (MimirStatement statement : new ArrayList<>(statements)) {
                statement.close();
            }
            session.close();
        } catch (MimirException e) {
            throw Errors.translate(e);
        } finally {
            closed = true;
            release.run();
        }
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public void abort(Executor executor) throws SQLException {
        close();
    }

    @Override
    public boolean isValid(int timeout) {
        if (closed) {
            return false;
        }
        try {
            session.prepare("SELECT 1").close();
            return true;
        } catch (MimirException e) {
            return false;
        }
    }

    @Override
    public DatabaseMetaData getMetaData() throws SQLException {
        requireOpen();
        return new MimirDatabaseMetaData(this);
    }

    @Override
    public void setReadOnly(boolean hint) throws SQLException {
        requireOpen();
        readOnly = hint;
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        requireOpen();
        return readOnly;
    }

    @Override
    public void setCatalog(@Nullable String catalog) throws SQLException {
        requireOpen();
    }

    @Override
    public @Nullable String getCatalog() throws SQLException {
        requireOpen();
        return MimirDatabaseMetaData.CATALOG;
    }

    @Override
    public void setSchema(@Nullable String schema) throws SQLException {
        requireOpen();
    }

    @Override
    public String getSchema() throws SQLException {
        requireOpen();
        return MimirDatabaseMetaData.SCHEMA;
    }

    @Override
    public @Nullable SQLWarning getWarnings() throws SQLException {
        requireOpen();
        return null;
    }

    @Override
    public void clearWarnings() throws SQLException {
        requireOpen();
    }

    @Override
    public Map<String, Class<?>> getTypeMap() throws SQLException {
        requireOpen();
        return Map.of();
    }

    @Override
    public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
        if (!map.isEmpty()) {
            throw Errors.unsupported("a type map");
        }
    }

    @Override
    public void setClientInfo(String name, @Nullable String value) {}

    @Override
    public void setClientInfo(Properties properties) {}

    @Override
    public @Nullable String getClientInfo(String name) throws SQLException {
        requireOpen();
        return null;
    }

    @Override
    public Properties getClientInfo() throws SQLException {
        requireOpen();
        return new Properties();
    }

    @Override
    public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
        requireOpen();
    }

    @Override
    public int getNetworkTimeout() throws SQLException {
        requireOpen();
        return 0;
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
        if (type.isInstance(this)) {
            return type.cast(this);
        }
        throw new SQLException("not a wrapper for " + type.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> type) {
        return type.isInstance(this);
    }

    /** A savepoint; its name is quoted when it is sent, so any name works. */
    private static final class MimirSavepoint implements Savepoint {
        private final String name;

        MimirSavepoint(String name) {
            this.name = name;
        }

        String sqlName() {
            return '"' + name.toLowerCase(Locale.ROOT).replace("\"", "\"\"") + '"';
        }

        @Override
        public int getSavepointId() throws SQLException {
            throw new SQLException("this is a named savepoint");
        }

        @Override
        public String getSavepointName() {
            return name;
        }
    }
}
