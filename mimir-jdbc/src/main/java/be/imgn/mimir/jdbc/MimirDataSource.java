package be.imgn.mimir.jdbc;

import be.imgn.mimir.Database;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/**
 * A source of connections to one Mimir database.
 *
 * <p>Created from a URL it behaves like {@link java.sql.DriverManager}: the database is opened for the first connection
 * and closed with the last. Created from a {@link Database} the application opened itself, it hands out connections to
 * that database and never closes it.
 */
public final class MimirDataSource implements DataSource {

    private final @Nullable String url;
    private final @Nullable Database database;

    /**
     * Creates a data source for a JDBC URL.
     *
     * @param url a URL of the form {@code jdbc:mimir:file:<directory>[?durability=sync|relaxed]}
     */
    public MimirDataSource(String url) {
        this.url = url;
        this.database = null;
    }

    /**
     * Creates a data source over a database that is already open and stays the caller's to close.
     *
     * @param database the open database
     */
    public MimirDataSource(Database database) {
        this.url = null;
        this.database = database;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Database open = database;
        String target = url;
        if (open != null) {
            return MimirConnection.over(open, "jdbc:mimir:embedded");
        }
        if (target == null || !target.startsWith(MimirDriver.URL_PREFIX)) {
            throw new SQLException("not a Mimir URL: " + target, "08001");
        }
        return MimirConnection.open(target, null);
    }

    @Override
    public Connection getConnection(@Nullable String username, @Nullable String password) throws SQLException {
        return getConnection();
    }

    @Override
    public @Nullable PrintWriter getLogWriter() {
        return null;
    }

    @Override
    public void setLogWriter(@Nullable PrintWriter out) {}

    @Override
    public void setLoginTimeout(int seconds) {}

    @Override
    public int getLoginTimeout() {
        return 0;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw Errors.unsupported("java.util.logging");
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
}
