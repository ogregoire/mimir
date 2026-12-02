package be.imgn.mimir.jdbc;

import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Struct;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executor;
import org.jspecify.annotations.Nullable;

/** A connection on which nothing is supported; {@link MimirConnection} overrides what the driver implements. */
abstract class UnsupportedConnection implements Connection {

    @Override
    public @Nullable Statement createStatement() throws SQLException {
        throw Errors.unsupported("createStatement");
    }

    @Override
    public @Nullable Statement createStatement(int p0, int p1) throws SQLException {
        throw Errors.unsupported("createStatement");
    }

    @Override
    public @Nullable Statement createStatement(int p0, int p1, int p2) throws SQLException {
        throw Errors.unsupported("createStatement");
    }

    @Override
    public @Nullable PreparedStatement prepareStatement(String p0) throws SQLException {
        throw Errors.unsupported("prepareStatement");
    }

    @Override
    public @Nullable PreparedStatement prepareStatement(String p0, int p1, int p2) throws SQLException {
        throw Errors.unsupported("prepareStatement");
    }

    @Override
    public @Nullable PreparedStatement prepareStatement(String p0, int p1, int p2, int p3) throws SQLException {
        throw Errors.unsupported("prepareStatement");
    }

    @Override
    public @Nullable PreparedStatement prepareStatement(String p0, int p1) throws SQLException {
        throw Errors.unsupported("prepareStatement");
    }

    @Override
    public @Nullable PreparedStatement prepareStatement(String p0, int[] p1) throws SQLException {
        throw Errors.unsupported("prepareStatement");
    }

    @Override
    public @Nullable PreparedStatement prepareStatement(String p0, String[] p1) throws SQLException {
        throw Errors.unsupported("prepareStatement");
    }

    @Override
    public @Nullable CallableStatement prepareCall(String p0) throws SQLException {
        throw Errors.unsupported("prepareCall");
    }

    @Override
    public @Nullable CallableStatement prepareCall(String p0, int p1, int p2) throws SQLException {
        throw Errors.unsupported("prepareCall");
    }

    @Override
    public @Nullable CallableStatement prepareCall(String p0, int p1, int p2, int p3) throws SQLException {
        throw Errors.unsupported("prepareCall");
    }

    @Override
    public @Nullable String nativeSQL(String p0) throws SQLException {
        throw Errors.unsupported("nativeSQL");
    }

    @Override
    public void setAutoCommit(boolean p0) throws SQLException {
        throw Errors.unsupported("setAutoCommit");
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        throw Errors.unsupported("getAutoCommit");
    }

    @Override
    public void commit() throws SQLException {
        throw Errors.unsupported("commit");
    }

    @Override
    public void rollback() throws SQLException {
        throw Errors.unsupported("rollback");
    }

    @Override
    public void rollback(Savepoint p0) throws SQLException {
        throw Errors.unsupported("rollback");
    }

    @Override
    public void close() throws SQLException {
        throw Errors.unsupported("close");
    }

    @Override
    public boolean isClosed() throws SQLException {
        throw Errors.unsupported("isClosed");
    }

    @Override
    public @Nullable DatabaseMetaData getMetaData() throws SQLException {
        throw Errors.unsupported("getMetaData");
    }

    @Override
    public void setReadOnly(boolean p0) throws SQLException {
        throw Errors.unsupported("setReadOnly");
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        throw Errors.unsupported("isReadOnly");
    }

    @Override
    public void setCatalog(String p0) throws SQLException {
        throw Errors.unsupported("setCatalog");
    }

    @Override
    public @Nullable String getCatalog() throws SQLException {
        throw Errors.unsupported("getCatalog");
    }

    @Override
    public void setTransactionIsolation(int p0) throws SQLException {
        throw Errors.unsupported("setTransactionIsolation");
    }

    @Override
    public int getTransactionIsolation() throws SQLException {
        throw Errors.unsupported("getTransactionIsolation");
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
    public @Nullable Map<String, Class<?>> getTypeMap() throws SQLException {
        throw Errors.unsupported("getTypeMap");
    }

    @Override
    public void setTypeMap(Map<String, Class<?>> p0) throws SQLException {
        throw Errors.unsupported("setTypeMap");
    }

    @Override
    public void setHoldability(int p0) throws SQLException {
        throw Errors.unsupported("setHoldability");
    }

    @Override
    public int getHoldability() throws SQLException {
        throw Errors.unsupported("getHoldability");
    }

    @Override
    public @Nullable Savepoint setSavepoint() throws SQLException {
        throw Errors.unsupported("setSavepoint");
    }

    @Override
    public @Nullable Savepoint setSavepoint(String p0) throws SQLException {
        throw Errors.unsupported("setSavepoint");
    }

    @Override
    public void releaseSavepoint(Savepoint p0) throws SQLException {
        throw Errors.unsupported("releaseSavepoint");
    }

    @Override
    public @Nullable Clob createClob() throws SQLException {
        throw Errors.unsupported("createClob");
    }

    @Override
    public @Nullable Blob createBlob() throws SQLException {
        throw Errors.unsupported("createBlob");
    }

    @Override
    public @Nullable NClob createNClob() throws SQLException {
        throw Errors.unsupported("createNClob");
    }

    @Override
    public @Nullable SQLXML createSQLXML() throws SQLException {
        throw Errors.unsupported("createSQLXML");
    }

    @Override
    public boolean isValid(int p0) throws SQLException {
        throw Errors.unsupported("isValid");
    }

    @Override
    public void setClientInfo(String p0, String p1) throws SQLClientInfoException {
        // nothing to do
    }

    @Override
    public void setClientInfo(Properties p0) throws SQLClientInfoException {
        // nothing to do
    }

    @Override
    public @Nullable String getClientInfo(String p0) throws SQLException {
        throw Errors.unsupported("getClientInfo");
    }

    @Override
    public @Nullable Properties getClientInfo() throws SQLException {
        throw Errors.unsupported("getClientInfo");
    }

    @Override
    public @Nullable Array createArrayOf(String p0, Object[] p1) throws SQLException {
        throw Errors.unsupported("createArrayOf");
    }

    @Override
    public @Nullable Struct createStruct(String p0, Object[] p1) throws SQLException {
        throw Errors.unsupported("createStruct");
    }

    @Override
    public void setSchema(String p0) throws SQLException {
        throw Errors.unsupported("setSchema");
    }

    @Override
    public @Nullable String getSchema() throws SQLException {
        throw Errors.unsupported("getSchema");
    }

    @Override
    public void abort(Executor p0) throws SQLException {
        throw Errors.unsupported("abort");
    }

    @Override
    public void setNetworkTimeout(Executor p0, int p1) throws SQLException {
        throw Errors.unsupported("setNetworkTimeout");
    }

    @Override
    public int getNetworkTimeout() throws SQLException {
        throw Errors.unsupported("getNetworkTimeout");
    }
}
