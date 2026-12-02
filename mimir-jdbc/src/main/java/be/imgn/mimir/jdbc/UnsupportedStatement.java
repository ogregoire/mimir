package be.imgn.mimir.jdbc;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import org.jspecify.annotations.Nullable;

/** A statement on which nothing is supported; {@link MimirStatement} overrides what the driver implements. */
abstract class UnsupportedStatement implements Statement {

    @Override
    public @Nullable ResultSet executeQuery(String p0) throws SQLException {
        throw Errors.unsupported("executeQuery");
    }

    @Override
    public int executeUpdate(String p0) throws SQLException {
        throw Errors.unsupported("executeUpdate");
    }

    @Override
    public int executeUpdate(String p0, int p1) throws SQLException {
        throw Errors.unsupported("executeUpdate");
    }

    @Override
    public int executeUpdate(String p0, int[] p1) throws SQLException {
        throw Errors.unsupported("executeUpdate");
    }

    @Override
    public int executeUpdate(String p0, String[] p1) throws SQLException {
        throw Errors.unsupported("executeUpdate");
    }

    @Override
    public void close() throws SQLException {
        throw Errors.unsupported("close");
    }

    @Override
    public int getMaxFieldSize() throws SQLException {
        throw Errors.unsupported("getMaxFieldSize");
    }

    @Override
    public void setMaxFieldSize(int p0) throws SQLException {
        throw Errors.unsupported("setMaxFieldSize");
    }

    @Override
    public int getMaxRows() throws SQLException {
        throw Errors.unsupported("getMaxRows");
    }

    @Override
    public void setMaxRows(int p0) throws SQLException {
        throw Errors.unsupported("setMaxRows");
    }

    @Override
    public void setEscapeProcessing(boolean p0) throws SQLException {
        throw Errors.unsupported("setEscapeProcessing");
    }

    @Override
    public int getQueryTimeout() throws SQLException {
        throw Errors.unsupported("getQueryTimeout");
    }

    @Override
    public void setQueryTimeout(int p0) throws SQLException {
        throw Errors.unsupported("setQueryTimeout");
    }

    @Override
    public void cancel() throws SQLException {
        throw Errors.unsupported("cancel");
    }

    @Override
    public @Nullable SQLWarning getWarnings() throws SQLException {
        throw Errors.unsupported("getWarnings");
    }

    @Override
    public void clearWarnings() throws SQLException {
        throw Errors.unsupported("clearWarnings");
    }

    @Override
    public void setCursorName(String p0) throws SQLException {
        throw Errors.unsupported("setCursorName");
    }

    @Override
    public boolean execute(String p0) throws SQLException {
        throw Errors.unsupported("execute");
    }

    @Override
    public boolean execute(String p0, int p1) throws SQLException {
        throw Errors.unsupported("execute");
    }

    @Override
    public boolean execute(String p0, int[] p1) throws SQLException {
        throw Errors.unsupported("execute");
    }

    @Override
    public boolean execute(String p0, String[] p1) throws SQLException {
        throw Errors.unsupported("execute");
    }

    @Override
    public @Nullable ResultSet getResultSet() throws SQLException {
        throw Errors.unsupported("getResultSet");
    }

    @Override
    public int getUpdateCount() throws SQLException {
        throw Errors.unsupported("getUpdateCount");
    }

    @Override
    public boolean getMoreResults() throws SQLException {
        throw Errors.unsupported("getMoreResults");
    }

    @Override
    public boolean getMoreResults(int p0) throws SQLException {
        throw Errors.unsupported("getMoreResults");
    }

    @Override
    public void setFetchDirection(int p0) throws SQLException {
        throw Errors.unsupported("setFetchDirection");
    }

    @Override
    public int getFetchDirection() throws SQLException {
        throw Errors.unsupported("getFetchDirection");
    }

    @Override
    public void setFetchSize(int p0) throws SQLException {
        throw Errors.unsupported("setFetchSize");
    }

    @Override
    public int getFetchSize() throws SQLException {
        throw Errors.unsupported("getFetchSize");
    }

    @Override
    public int getResultSetConcurrency() throws SQLException {
        throw Errors.unsupported("getResultSetConcurrency");
    }

    @Override
    public int getResultSetType() throws SQLException {
        throw Errors.unsupported("getResultSetType");
    }

    @Override
    public void addBatch(String p0) throws SQLException {
        throw Errors.unsupported("addBatch");
    }

    @Override
    public void clearBatch() throws SQLException {
        throw Errors.unsupported("clearBatch");
    }

    @Override
    public int @Nullable [] executeBatch() throws SQLException {
        throw Errors.unsupported("executeBatch");
    }

    @Override
    public @Nullable Connection getConnection() throws SQLException {
        throw Errors.unsupported("getConnection");
    }

    @Override
    public @Nullable ResultSet getGeneratedKeys() throws SQLException {
        throw Errors.unsupported("getGeneratedKeys");
    }

    @Override
    public int getResultSetHoldability() throws SQLException {
        throw Errors.unsupported("getResultSetHoldability");
    }

    @Override
    public boolean isClosed() throws SQLException {
        throw Errors.unsupported("isClosed");
    }

    @Override
    public void setPoolable(boolean p0) throws SQLException {
        throw Errors.unsupported("setPoolable");
    }

    @Override
    public boolean isPoolable() throws SQLException {
        throw Errors.unsupported("isPoolable");
    }

    @Override
    public void closeOnCompletion() throws SQLException {
        throw Errors.unsupported("closeOnCompletion");
    }

    @Override
    public boolean isCloseOnCompletion() throws SQLException {
        throw Errors.unsupported("isCloseOnCompletion");
    }
}
