package be.imgn.mimir;

import org.jspecify.annotations.Nullable;

/**
 * The outcome of a statement: a sequence of rows, an update count, or both.
 *
 * <p>The rows of a query are computed as they are asked for, from the data as it was when the statement started; an
 * error in a row is therefore thrown by {@link #next()}. A rollback in the session closes its open results.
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
     * @throws MimirException if computing the row fails, or with SQLSTATE 24000 if a rollback closed the result
     */
    boolean next();

    /**
     * Returns a value of the current row.
     *
     * @param column the column index, from zero
     * @return the value, or null for SQL NULL
     * @throws MimirException with SQLSTATE 24000 if there is no current row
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
