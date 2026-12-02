package be.imgn.mimir.jdbc;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Date;
import java.sql.NClob;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.RowId;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The parts of a result set that need no knowledge of the rows: every getter by column label finds the column and calls
 * the getter by index, and updating and scrolling are refused.
 */
abstract class ResultSetBase implements ResultSet {

    @Override
    @Deprecated
    public @Nullable InputStream getUnicodeStream(int p0) throws SQLException {
        throw Errors.unsupported("getUnicodeStream");
    }

    @Override
    @Deprecated
    public @Nullable InputStream getUnicodeStream(String p0) throws SQLException {
        return getUnicodeStream(findColumn(p0));
    }

    @Override
    public @Nullable String getString(String p0) throws SQLException {
        return getString(findColumn(p0));
    }

    @Override
    public boolean getBoolean(String p0) throws SQLException {
        return getBoolean(findColumn(p0));
    }

    @Override
    public byte getByte(String p0) throws SQLException {
        return getByte(findColumn(p0));
    }

    @Override
    public short getShort(String p0) throws SQLException {
        return getShort(findColumn(p0));
    }

    @Override
    public int getInt(String p0) throws SQLException {
        return getInt(findColumn(p0));
    }

    @Override
    public long getLong(String p0) throws SQLException {
        return getLong(findColumn(p0));
    }

    @Override
    public float getFloat(String p0) throws SQLException {
        return getFloat(findColumn(p0));
    }

    @Override
    public double getDouble(String p0) throws SQLException {
        return getDouble(findColumn(p0));
    }

    @Override
    @Deprecated
    public @Nullable BigDecimal getBigDecimal(String p0, int p1) throws SQLException {
        return getBigDecimal(findColumn(p0), p1);
    }

    @Override
    public @Nullable BigDecimal getBigDecimal(String p0) throws SQLException {
        return getBigDecimal(findColumn(p0));
    }

    @Override
    public byte @Nullable [] getBytes(String p0) throws SQLException {
        return getBytes(findColumn(p0));
    }

    @Override
    public @Nullable Date getDate(String p0) throws SQLException {
        return getDate(findColumn(p0));
    }

    @Override
    public @Nullable Date getDate(String p0, Calendar p1) throws SQLException {
        return getDate(findColumn(p0), p1);
    }

    @Override
    public @Nullable Time getTime(String p0) throws SQLException {
        return getTime(findColumn(p0));
    }

    @Override
    public @Nullable Time getTime(String p0, Calendar p1) throws SQLException {
        return getTime(findColumn(p0), p1);
    }

    @Override
    public @Nullable Timestamp getTimestamp(String p0) throws SQLException {
        return getTimestamp(findColumn(p0));
    }

    @Override
    public @Nullable Timestamp getTimestamp(String p0, Calendar p1) throws SQLException {
        return getTimestamp(findColumn(p0), p1);
    }

    @Override
    public @Nullable InputStream getAsciiStream(String p0) throws SQLException {
        return getAsciiStream(findColumn(p0));
    }

    @Override
    public @Nullable InputStream getBinaryStream(String p0) throws SQLException {
        return getBinaryStream(findColumn(p0));
    }

    @Override
    public @Nullable String getCursorName() throws SQLException {
        throw Errors.unsupported("getCursorName");
    }

    @Override
    public @Nullable Object getObject(String p0) throws SQLException {
        return getObject(findColumn(p0));
    }

    @Override
    public @Nullable Object getObject(String p0, Map<String, Class<?>> p1) throws SQLException {
        return getObject(findColumn(p0), p1);
    }

    @Override
    public <T> @Nullable T getObject(String p0, Class<T> p1) throws SQLException {
        return getObject(findColumn(p0), p1);
    }

    @Override
    public @Nullable Reader getCharacterStream(String p0) throws SQLException {
        return getCharacterStream(findColumn(p0));
    }

    @Override
    public boolean isLast() throws SQLException {
        throw Errors.unsupported("isLast");
    }

    @Override
    public void beforeFirst() throws SQLException {
        throw Errors.unsupported("beforeFirst");
    }

    @Override
    public void afterLast() throws SQLException {
        throw Errors.unsupported("afterLast");
    }

    @Override
    public boolean first() throws SQLException {
        throw Errors.unsupported("first");
    }

    @Override
    public boolean last() throws SQLException {
        throw Errors.unsupported("last");
    }

    @Override
    public boolean absolute(int p0) throws SQLException {
        throw Errors.unsupported("absolute");
    }

    @Override
    public boolean relative(int p0) throws SQLException {
        throw Errors.unsupported("relative");
    }

    @Override
    public boolean previous() throws SQLException {
        throw Errors.unsupported("previous");
    }

    @Override
    public boolean rowUpdated() throws SQLException {
        throw Errors.unsupported("rowUpdated");
    }

    @Override
    public boolean rowInserted() throws SQLException {
        throw Errors.unsupported("rowInserted");
    }

    @Override
    public boolean rowDeleted() throws SQLException {
        throw Errors.unsupported("rowDeleted");
    }

    @Override
    public void updateNull(int p0) throws SQLException {
        throw Errors.unsupported("updateNull");
    }

    @Override
    public void updateNull(String p0) throws SQLException {
        updateNull(findColumn(p0));
    }

    @Override
    public void updateBoolean(int p0, boolean p1) throws SQLException {
        throw Errors.unsupported("updateBoolean");
    }

    @Override
    public void updateBoolean(String p0, boolean p1) throws SQLException {
        updateBoolean(findColumn(p0), p1);
    }

    @Override
    public void updateByte(int p0, byte p1) throws SQLException {
        throw Errors.unsupported("updateByte");
    }

    @Override
    public void updateByte(String p0, byte p1) throws SQLException {
        updateByte(findColumn(p0), p1);
    }

    @Override
    public void updateShort(int p0, short p1) throws SQLException {
        throw Errors.unsupported("updateShort");
    }

    @Override
    public void updateShort(String p0, short p1) throws SQLException {
        updateShort(findColumn(p0), p1);
    }

    @Override
    public void updateInt(int p0, int p1) throws SQLException {
        throw Errors.unsupported("updateInt");
    }

    @Override
    public void updateInt(String p0, int p1) throws SQLException {
        updateInt(findColumn(p0), p1);
    }

    @Override
    public void updateLong(int p0, long p1) throws SQLException {
        throw Errors.unsupported("updateLong");
    }

    @Override
    public void updateLong(String p0, long p1) throws SQLException {
        updateLong(findColumn(p0), p1);
    }

    @Override
    public void updateFloat(int p0, float p1) throws SQLException {
        throw Errors.unsupported("updateFloat");
    }

    @Override
    public void updateFloat(String p0, float p1) throws SQLException {
        updateFloat(findColumn(p0), p1);
    }

    @Override
    public void updateDouble(int p0, double p1) throws SQLException {
        throw Errors.unsupported("updateDouble");
    }

    @Override
    public void updateDouble(String p0, double p1) throws SQLException {
        updateDouble(findColumn(p0), p1);
    }

    @Override
    public void updateBigDecimal(int p0, BigDecimal p1) throws SQLException {
        throw Errors.unsupported("updateBigDecimal");
    }

    @Override
    public void updateBigDecimal(String p0, BigDecimal p1) throws SQLException {
        updateBigDecimal(findColumn(p0), p1);
    }

    @Override
    public void updateString(int p0, String p1) throws SQLException {
        throw Errors.unsupported("updateString");
    }

    @Override
    public void updateString(String p0, String p1) throws SQLException {
        updateString(findColumn(p0), p1);
    }

    @Override
    public void updateBytes(int p0, byte[] p1) throws SQLException {
        throw Errors.unsupported("updateBytes");
    }

    @Override
    public void updateBytes(String p0, byte[] p1) throws SQLException {
        updateBytes(findColumn(p0), p1);
    }

    @Override
    public void updateDate(int p0, Date p1) throws SQLException {
        throw Errors.unsupported("updateDate");
    }

    @Override
    public void updateDate(String p0, Date p1) throws SQLException {
        updateDate(findColumn(p0), p1);
    }

    @Override
    public void updateTime(int p0, Time p1) throws SQLException {
        throw Errors.unsupported("updateTime");
    }

    @Override
    public void updateTime(String p0, Time p1) throws SQLException {
        updateTime(findColumn(p0), p1);
    }

    @Override
    public void updateTimestamp(int p0, Timestamp p1) throws SQLException {
        throw Errors.unsupported("updateTimestamp");
    }

    @Override
    public void updateTimestamp(String p0, Timestamp p1) throws SQLException {
        updateTimestamp(findColumn(p0), p1);
    }

    @Override
    public void updateAsciiStream(int p0, InputStream p1, int p2) throws SQLException {
        throw Errors.unsupported("updateAsciiStream");
    }

    @Override
    public void updateAsciiStream(String p0, InputStream p1, int p2) throws SQLException {
        updateAsciiStream(findColumn(p0), p1, p2);
    }

    @Override
    public void updateAsciiStream(int p0, InputStream p1, long p2) throws SQLException {
        throw Errors.unsupported("updateAsciiStream");
    }

    @Override
    public void updateAsciiStream(String p0, InputStream p1, long p2) throws SQLException {
        updateAsciiStream(findColumn(p0), p1, p2);
    }

    @Override
    public void updateAsciiStream(int p0, InputStream p1) throws SQLException {
        throw Errors.unsupported("updateAsciiStream");
    }

    @Override
    public void updateAsciiStream(String p0, InputStream p1) throws SQLException {
        updateAsciiStream(findColumn(p0), p1);
    }

    @Override
    public void updateBinaryStream(int p0, InputStream p1, int p2) throws SQLException {
        throw Errors.unsupported("updateBinaryStream");
    }

    @Override
    public void updateBinaryStream(String p0, InputStream p1, int p2) throws SQLException {
        updateBinaryStream(findColumn(p0), p1, p2);
    }

    @Override
    public void updateBinaryStream(int p0, InputStream p1, long p2) throws SQLException {
        throw Errors.unsupported("updateBinaryStream");
    }

    @Override
    public void updateBinaryStream(String p0, InputStream p1, long p2) throws SQLException {
        updateBinaryStream(findColumn(p0), p1, p2);
    }

    @Override
    public void updateBinaryStream(int p0, InputStream p1) throws SQLException {
        throw Errors.unsupported("updateBinaryStream");
    }

    @Override
    public void updateBinaryStream(String p0, InputStream p1) throws SQLException {
        updateBinaryStream(findColumn(p0), p1);
    }

    @Override
    public void updateCharacterStream(int p0, Reader p1, int p2) throws SQLException {
        throw Errors.unsupported("updateCharacterStream");
    }

    @Override
    public void updateCharacterStream(String p0, Reader p1, int p2) throws SQLException {
        updateCharacterStream(findColumn(p0), p1, p2);
    }

    @Override
    public void updateCharacterStream(int p0, Reader p1, long p2) throws SQLException {
        throw Errors.unsupported("updateCharacterStream");
    }

    @Override
    public void updateCharacterStream(String p0, Reader p1, long p2) throws SQLException {
        updateCharacterStream(findColumn(p0), p1, p2);
    }

    @Override
    public void updateCharacterStream(int p0, Reader p1) throws SQLException {
        throw Errors.unsupported("updateCharacterStream");
    }

    @Override
    public void updateCharacterStream(String p0, Reader p1) throws SQLException {
        updateCharacterStream(findColumn(p0), p1);
    }

    @Override
    public void updateObject(int p0, Object p1, int p2) throws SQLException {
        throw Errors.unsupported("updateObject");
    }

    @Override
    public void updateObject(int p0, Object p1) throws SQLException {
        throw Errors.unsupported("updateObject");
    }

    @Override
    public void updateObject(String p0, Object p1, int p2) throws SQLException {
        updateObject(findColumn(p0), p1, p2);
    }

    @Override
    public void updateObject(String p0, Object p1) throws SQLException {
        updateObject(findColumn(p0), p1);
    }

    @Override
    public void insertRow() throws SQLException {
        throw Errors.unsupported("insertRow");
    }

    @Override
    public void updateRow() throws SQLException {
        throw Errors.unsupported("updateRow");
    }

    @Override
    public void deleteRow() throws SQLException {
        throw Errors.unsupported("deleteRow");
    }

    @Override
    public void refreshRow() throws SQLException {
        throw Errors.unsupported("refreshRow");
    }

    @Override
    public void cancelRowUpdates() throws SQLException {
        throw Errors.unsupported("cancelRowUpdates");
    }

    @Override
    public void moveToInsertRow() throws SQLException {
        throw Errors.unsupported("moveToInsertRow");
    }

    @Override
    public void moveToCurrentRow() throws SQLException {
        throw Errors.unsupported("moveToCurrentRow");
    }

    @Override
    public @Nullable Ref getRef(int p0) throws SQLException {
        throw Errors.unsupported("getRef");
    }

    @Override
    public @Nullable Ref getRef(String p0) throws SQLException {
        return getRef(findColumn(p0));
    }

    @Override
    public @Nullable Blob getBlob(int p0) throws SQLException {
        throw Errors.unsupported("getBlob");
    }

    @Override
    public @Nullable Blob getBlob(String p0) throws SQLException {
        return getBlob(findColumn(p0));
    }

    @Override
    public @Nullable Clob getClob(int p0) throws SQLException {
        throw Errors.unsupported("getClob");
    }

    @Override
    public @Nullable Clob getClob(String p0) throws SQLException {
        return getClob(findColumn(p0));
    }

    @Override
    public @Nullable Array getArray(int p0) throws SQLException {
        throw Errors.unsupported("getArray");
    }

    @Override
    public @Nullable Array getArray(String p0) throws SQLException {
        return getArray(findColumn(p0));
    }

    @Override
    public @Nullable URL getURL(int p0) throws SQLException {
        throw Errors.unsupported("getURL");
    }

    @Override
    public @Nullable URL getURL(String p0) throws SQLException {
        return getURL(findColumn(p0));
    }

    @Override
    public void updateRef(int p0, Ref p1) throws SQLException {
        throw Errors.unsupported("updateRef");
    }

    @Override
    public void updateRef(String p0, Ref p1) throws SQLException {
        updateRef(findColumn(p0), p1);
    }

    @Override
    public void updateBlob(int p0, Blob p1) throws SQLException {
        throw Errors.unsupported("updateBlob");
    }

    @Override
    public void updateBlob(String p0, Blob p1) throws SQLException {
        updateBlob(findColumn(p0), p1);
    }

    @Override
    public void updateBlob(int p0, InputStream p1, long p2) throws SQLException {
        throw Errors.unsupported("updateBlob");
    }

    @Override
    public void updateBlob(String p0, InputStream p1, long p2) throws SQLException {
        updateBlob(findColumn(p0), p1, p2);
    }

    @Override
    public void updateBlob(int p0, InputStream p1) throws SQLException {
        throw Errors.unsupported("updateBlob");
    }

    @Override
    public void updateBlob(String p0, InputStream p1) throws SQLException {
        updateBlob(findColumn(p0), p1);
    }

    @Override
    public void updateClob(int p0, Clob p1) throws SQLException {
        throw Errors.unsupported("updateClob");
    }

    @Override
    public void updateClob(String p0, Clob p1) throws SQLException {
        updateClob(findColumn(p0), p1);
    }

    @Override
    public void updateClob(int p0, Reader p1, long p2) throws SQLException {
        throw Errors.unsupported("updateClob");
    }

    @Override
    public void updateClob(String p0, Reader p1, long p2) throws SQLException {
        updateClob(findColumn(p0), p1, p2);
    }

    @Override
    public void updateClob(int p0, Reader p1) throws SQLException {
        throw Errors.unsupported("updateClob");
    }

    @Override
    public void updateClob(String p0, Reader p1) throws SQLException {
        updateClob(findColumn(p0), p1);
    }

    @Override
    public void updateArray(int p0, Array p1) throws SQLException {
        throw Errors.unsupported("updateArray");
    }

    @Override
    public void updateArray(String p0, Array p1) throws SQLException {
        updateArray(findColumn(p0), p1);
    }

    @Override
    public @Nullable RowId getRowId(int p0) throws SQLException {
        throw Errors.unsupported("getRowId");
    }

    @Override
    public @Nullable RowId getRowId(String p0) throws SQLException {
        return getRowId(findColumn(p0));
    }

    @Override
    public void updateRowId(int p0, RowId p1) throws SQLException {
        throw Errors.unsupported("updateRowId");
    }

    @Override
    public void updateRowId(String p0, RowId p1) throws SQLException {
        updateRowId(findColumn(p0), p1);
    }

    @Override
    public void updateNString(int p0, String p1) throws SQLException {
        throw Errors.unsupported("updateNString");
    }

    @Override
    public void updateNString(String p0, String p1) throws SQLException {
        updateNString(findColumn(p0), p1);
    }

    @Override
    public void updateNClob(int p0, NClob p1) throws SQLException {
        throw Errors.unsupported("updateNClob");
    }

    @Override
    public void updateNClob(String p0, NClob p1) throws SQLException {
        updateNClob(findColumn(p0), p1);
    }

    @Override
    public void updateNClob(int p0, Reader p1, long p2) throws SQLException {
        throw Errors.unsupported("updateNClob");
    }

    @Override
    public void updateNClob(String p0, Reader p1, long p2) throws SQLException {
        updateNClob(findColumn(p0), p1, p2);
    }

    @Override
    public void updateNClob(int p0, Reader p1) throws SQLException {
        throw Errors.unsupported("updateNClob");
    }

    @Override
    public void updateNClob(String p0, Reader p1) throws SQLException {
        updateNClob(findColumn(p0), p1);
    }

    @Override
    public @Nullable NClob getNClob(int p0) throws SQLException {
        throw Errors.unsupported("getNClob");
    }

    @Override
    public @Nullable NClob getNClob(String p0) throws SQLException {
        return getNClob(findColumn(p0));
    }

    @Override
    public @Nullable SQLXML getSQLXML(int p0) throws SQLException {
        throw Errors.unsupported("getSQLXML");
    }

    @Override
    public @Nullable SQLXML getSQLXML(String p0) throws SQLException {
        return getSQLXML(findColumn(p0));
    }

    @Override
    public void updateSQLXML(int p0, SQLXML p1) throws SQLException {
        throw Errors.unsupported("updateSQLXML");
    }

    @Override
    public void updateSQLXML(String p0, SQLXML p1) throws SQLException {
        updateSQLXML(findColumn(p0), p1);
    }

    @Override
    public @Nullable String getNString(String p0) throws SQLException {
        return getNString(findColumn(p0));
    }

    @Override
    public @Nullable Reader getNCharacterStream(String p0) throws SQLException {
        return getNCharacterStream(findColumn(p0));
    }

    @Override
    public void updateNCharacterStream(int p0, Reader p1, long p2) throws SQLException {
        throw Errors.unsupported("updateNCharacterStream");
    }

    @Override
    public void updateNCharacterStream(String p0, Reader p1, long p2) throws SQLException {
        updateNCharacterStream(findColumn(p0), p1, p2);
    }

    @Override
    public void updateNCharacterStream(int p0, Reader p1) throws SQLException {
        throw Errors.unsupported("updateNCharacterStream");
    }

    @Override
    public void updateNCharacterStream(String p0, Reader p1) throws SQLException {
        updateNCharacterStream(findColumn(p0), p1);
    }
}
