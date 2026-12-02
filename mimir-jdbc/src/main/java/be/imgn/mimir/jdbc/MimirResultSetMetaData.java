package be.imgn.mimir.jdbc;

import be.imgn.mimir.DataType;
import be.imgn.mimir.Result;
import be.imgn.mimir.TypeKind;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The columns of a result: their labels and types, as the engine reported them when the result was produced. */
final class MimirResultSetMetaData implements ResultSetMetaData {

    private final List<String> names = new ArrayList<>();
    private final List<DataType> types = new ArrayList<>();

    MimirResultSetMetaData(Result result) {
        for (int i = 0; i < result.columnCount(); i++) {
            names.add(result.columnName(i));
            types.add(result.columnType(i));
        }
    }

    /** The declared type of a column numbered from one. */
    DataType type(int column) throws SQLException {
        if (column < 1 || column > types.size()) {
            throw new SQLException(
                    "column index " + column + " is out of range: the result has " + types.size() + " columns",
                    "42703");
        }
        return types.get(column - 1);
    }

    /** The number, from one, of the first column with a label, compared without regard to case; 0 if none. */
    int find(String label) {
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equalsIgnoreCase(label)) {
                return i + 1;
            }
        }
        return 0;
    }

    @Override
    public int getColumnCount() {
        return names.size();
    }

    @Override
    public String getColumnLabel(int column) throws SQLException {
        type(column);
        return names.get(column - 1);
    }

    @Override
    public String getColumnName(int column) throws SQLException {
        return getColumnLabel(column);
    }

    @Override
    public int getColumnType(int column) throws SQLException {
        return TypeInfo.of(type(column).kind()).jdbcType();
    }

    @Override
    public String getColumnTypeName(int column) throws SQLException {
        return TypeInfo.name(type(column));
    }

    @Override
    public String getColumnClassName(int column) throws SQLException {
        return TypeInfo.of(type(column).kind()).javaClass().getName();
    }

    @Override
    public int getPrecision(int column) throws SQLException {
        return TypeInfo.precision(type(column));
    }

    @Override
    public int getScale(int column) throws SQLException {
        return TypeInfo.scale(type(column));
    }

    @Override
    public int getColumnDisplaySize(int column) throws SQLException {
        return TypeInfo.displaySize(type(column));
    }

    @Override
    public boolean isSigned(int column) throws SQLException {
        return TypeInfo.of(type(column).kind()).signed();
    }

    @Override
    public boolean isCaseSensitive(int column) throws SQLException {
        TypeKind kind = type(column).kind();
        return kind == TypeKind.TEXT || kind == TypeKind.UNKNOWN;
    }

    @Override
    public int isNullable(int column) throws SQLException {
        type(column);
        return ResultSetMetaData.columnNullableUnknown;
    }

    @Override
    public boolean isAutoIncrement(int column) throws SQLException {
        type(column);
        return false;
    }

    @Override
    public boolean isSearchable(int column) throws SQLException {
        type(column);
        return true;
    }

    @Override
    public boolean isCurrency(int column) throws SQLException {
        type(column);
        return false;
    }

    @Override
    public boolean isReadOnly(int column) throws SQLException {
        type(column);
        return true;
    }

    @Override
    public boolean isWritable(int column) throws SQLException {
        type(column);
        return false;
    }

    @Override
    public boolean isDefinitelyWritable(int column) throws SQLException {
        type(column);
        return false;
    }

    @Override
    public String getSchemaName(int column) throws SQLException {
        type(column);
        return "";
    }

    @Override
    public String getTableName(int column) throws SQLException {
        type(column);
        return "";
    }

    @Override
    public String getCatalogName(int column) throws SQLException {
        type(column);
        return "";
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
