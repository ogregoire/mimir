package be.imgn.mimir.jdbc;

import java.sql.Connection;
import java.sql.SQLException;

/** What the database offers and contains. Only its identity is filled in so far. */
final class MimirDatabaseMetaData extends MetaDataDefaults {

    static final String CATALOG = "mimir";
    static final String SCHEMA = "public";

    private final MimirConnection connection;

    MimirDatabaseMetaData(MimirConnection connection) {
        this.connection = connection;
    }

    @Override
    public Connection getConnection() {
        return connection;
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
