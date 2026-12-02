package be.imgn.mimir.jdbc;

import java.math.BigDecimal;
import java.net.URL;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Date;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.Ref;
import java.sql.RowId;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Time;
import java.sql.Timestamp;
import org.jspecify.annotations.Nullable;

/**
 * The setters of a prepared statement that simply hand their value on: each one binds it to its parameter. The ones for
 * values this driver has no use for are refused.
 */
abstract class ParameterSetters extends MimirStatement implements PreparedStatement {

    ParameterSetters(MimirConnection connection) {
        super(connection);
    }

    /** Binds a value, converted to what the engine accepts, to a parameter numbered from one. */
    abstract void bind(int parameter, @Nullable Object value) throws SQLException;

    @Override
    public void setBoolean(int p0, boolean p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setByte(int p0, byte p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setShort(int p0, short p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setInt(int p0, int p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setLong(int p0, long p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setFloat(int p0, float p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setDouble(int p0, double p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setBigDecimal(int p0, BigDecimal p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setString(int p0, String p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setBytes(int p0, byte[] p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setDate(int p0, Date p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setTime(int p0, Time p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setTimestamp(int p0, Timestamp p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setRef(int p0, Ref p1) throws SQLException {
        throw Errors.unsupported("setRef");
    }

    @Override
    public void setBlob(int p0, Blob p1) throws SQLException {
        throw Errors.unsupported("setBlob");
    }

    @Override
    public void setClob(int p0, Clob p1) throws SQLException {
        throw Errors.unsupported("setClob");
    }

    @Override
    public void setArray(int p0, Array p1) throws SQLException {
        throw Errors.unsupported("setArray");
    }

    @Override
    public void setURL(int p0, URL p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setRowId(int p0, RowId p1) throws SQLException {
        throw Errors.unsupported("setRowId");
    }

    @Override
    public void setNString(int p0, String p1) throws SQLException {
        bind(p0, p1);
    }

    @Override
    public void setNClob(int p0, NClob p1) throws SQLException {
        throw Errors.unsupported("setNClob");
    }

    @Override
    public void setSQLXML(int p0, SQLXML p1) throws SQLException {
        throw Errors.unsupported("setSQLXML");
    }
}
