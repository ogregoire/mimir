package be.imgn.mimir.jdbc;

import java.sql.ParameterMetaData;
import java.sql.SQLException;
import java.sql.Types;

/**
 * What is known about the parameters of a prepared statement: their number. The engine types a parameter by the value
 * it is given, so nothing else can be said before execution.
 */
final class MimirParameterMetaData implements ParameterMetaData {

    private final int count;

    MimirParameterMetaData(int count) {
        this.count = count;
    }

    @Override
    public int getParameterCount() {
        return count;
    }

    @Override
    public int isNullable(int parameter) {
        return ParameterMetaData.parameterNullableUnknown;
    }

    @Override
    public boolean isSigned(int parameter) {
        return true;
    }

    @Override
    public int getPrecision(int parameter) {
        return 0;
    }

    @Override
    public int getScale(int parameter) {
        return 0;
    }

    @Override
    public int getParameterType(int parameter) {
        return Types.VARCHAR;
    }

    @Override
    public String getParameterTypeName(int parameter) {
        return "text";
    }

    @Override
    public String getParameterClassName(int parameter) {
        return Object.class.getName();
    }

    @Override
    public int getParameterMode(int parameter) {
        return ParameterMetaData.parameterModeIn;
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
