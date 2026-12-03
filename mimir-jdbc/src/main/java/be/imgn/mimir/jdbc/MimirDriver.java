package be.imgn.mimir.jdbc;

import be.imgn.mimir.SqlState;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * The Mimir JDBC driver.
 *
 * <p>URL forms: {@code jdbc:mimir:file:<path>} opens an embedded database stored in a directory.
 * {@code ?durability=sync|relaxed}, or the connection property {@code durability}, chooses how safe a commit is when it
 * returns. Connections to the same directory share one database, opened for the first and closed with the last.
 * {@code jdbc:mimir:mem:<name>} and {@code jdbc:mimir://host:port/db} are reserved for in-memory databases and remote
 * servers.
 */
public final class MimirDriver implements Driver {

    /** The prefix shared by every Mimir JDBC URL. */
    public static final String URL_PREFIX = "jdbc:mimir:";

    static {
        try {
            DriverManager.registerDriver(new MimirDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Creates the driver; called by {@link java.util.ServiceLoader}. */
    public MimirDriver() {}

    @Override
    public @Nullable Connection connect(String url, @Nullable Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }
        return MimirConnection.open(url, info);
    }

    @Override
    public boolean acceptsURL(@Nullable String url) {
        return url != null && url.startsWith(URL_PREFIX);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, @Nullable Properties info) {
        DriverPropertyInfo durability = new DriverPropertyInfo(JdbcUrl.DURABILITY, "sync");
        durability.description = "how safe a commit is when it returns";
        durability.choices = new String[] {"sync", "relaxed", "async"};
        DriverPropertyInfo lock = new DriverPropertyInfo(JdbcUrl.LOCK_TIMEOUT, "0");
        lock.description = "milliseconds a statement waits for a lock, 0 for no limit";
        DriverPropertyInfo statement = new DriverPropertyInfo(JdbcUrl.STATEMENT_TIMEOUT, "0");
        statement.description = "milliseconds a statement runs, 0 for no limit";
        return new DriverPropertyInfo[] {durability, lock, statement};
    }

    @Override
    public int getMajorVersion() {
        return 0;
    }

    @Override
    public int getMinorVersion() {
        return 1;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("java.util.logging is not used", SqlState.FEATURE_NOT_SUPPORTED);
    }
}
