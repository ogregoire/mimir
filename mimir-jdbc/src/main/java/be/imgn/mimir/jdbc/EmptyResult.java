package be.imgn.mimir.jdbc;

import be.imgn.mimir.DataType;
import be.imgn.mimir.Result;
import org.jspecify.annotations.Nullable;

/** A result without columns or rows, for the keys of a statement that generated none. */
final class EmptyResult implements Result {

    @Override
    public int columnCount() {
        return 0;
    }

    @Override
    public String columnName(int column) {
        throw new IndexOutOfBoundsException(column);
    }

    @Override
    public DataType columnType(int column) {
        throw new IndexOutOfBoundsException(column);
    }

    @Override
    public boolean next() {
        return false;
    }

    @Override
    public @Nullable Object get(int column) {
        throw new IndexOutOfBoundsException(column);
    }

    @Override
    public long updateCount() {
        return 0;
    }

    @Override
    public void close() {}
}
