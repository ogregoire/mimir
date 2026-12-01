package be.imgn.mimir.jdbc;

import be.imgn.mimir.MimirException;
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
        throw toSqlException(
                new MimirException(SqlState.FEATURE_NOT_SUPPORTED, "connections are not implemented yet: " + url));
    }

    @Override
    public boolean acceptsURL(@Nullable String url) {
        return url != null && url.startsWith(URL_PREFIX);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, @Nullable Properties info) {
        return new DriverPropertyInfo[0];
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

    /** Converts an engine failure into its JDBC counterpart, keeping the SQLSTATE. */
    static SQLException toSqlException(MimirException e) {
        if (SqlState.FEATURE_NOT_SUPPORTED.equals(e.sqlState())) {
            return new SQLFeatureNotSupportedException(e.getMessage(), e.sqlState(), e);
        }
        return new SQLException(e.getMessage(), e.sqlState(), e);
    }
}
