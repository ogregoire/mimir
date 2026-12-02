package be.imgn.mimir;

import org.jspecify.annotations.Nullable;

/**
 * The outcome of a statement: a sequence of rows, an update count, or both.
 *
 * <p>Values use Java types: {@code Long} for every integer type, {@code Double} for floating point, {@code BigDecimal}
 * for {@code NUMERIC}, {@code String}, {@code Boolean}, {@code byte[]}, {@code java.time} types for dates and times,
 * and {@code java.util.UUID}.
 */
public interface Result extends AutoCloseable {

    /**
     * Returns the number of columns.
     *
     * @return the column count, zero for a statement that returns no rows
     */
    int columnCount();

    /**
     * Returns the name of a column.
     *
     * @param column the column index, from zero
     * @return the column name
     */
    String columnName(int column);

    /**
     * Returns the type of a column.
     *
     * @param column the column index, from zero
     * @return the column type
     */
    DataType columnType(int column);

    /**
     * Moves to the next row.
     *
     * @return {@code false} when there are no more rows
     */
    boolean next();

    /**
     * Returns a value of the current row.
     *
     * @param column the column index, from zero
     * @return the value, or null for SQL NULL
     */
    @Nullable
    Object get(int column);

    /**
     * Returns the number of rows the statement inserted, updated or deleted.
     *
     * @return the update count
     */
    long updateCount();

    /** Releases the result. */
    @Override
    void close();
}
