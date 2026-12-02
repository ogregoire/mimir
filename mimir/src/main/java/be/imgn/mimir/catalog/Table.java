package be.imgn.mimir.catalog;

import be.imgn.mimir.DataType;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.storage.HeapFile;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** A table: its columns, constraints, storage and indexes. */
public final class Table {

    /** The value of {@link #identity()} before the counter has been initialised. */
    public static final long IDENTITY_UNKNOWN = -1L;

    private final String name;
    private final List<Column> columns;
    private final DataType[] types;
    private final List<Expr> checks;
    private final HeapFile heap;
    private final long catalogTid;
    private final List<Index> indexes = new CopyOnWriteArrayList<>();
    private final AtomicLong identity = new AtomicLong(IDENTITY_UNKNOWN);
    private final ReentrantLock keyLock = new ReentrantLock();

    Table(String name, List<Column> columns, List<Expr> checks, HeapFile heap, long catalogTid) {
        this.name = name;
        this.columns = List.copyOf(columns);
        this.types = columns.stream().map(Column::type).toArray(DataType[]::new);
        this.checks = List.copyOf(checks);
        this.heap = heap;
        this.catalogTid = catalogTid;
    }

    /**
     * Returns the table name.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * Returns the columns in declaration order.
     *
     * @return the columns
     */
    public List<Column> columns() {
        return columns;
    }

    /**
     * Returns the column types in declaration order. The array must not be modified.
     *
     * @return the types
     */
    public DataType[] types() {
        return types;
    }

    /**
     * Returns the conditions every row must satisfy.
     *
     * @return the {@code CHECK} expressions
     */
    public List<Expr> checks() {
        return checks;
    }

    /**
     * Returns the heap file storing the rows.
     *
     * @return the heap
     */
    public HeapFile heap() {
        return heap;
    }

    /**
     * Returns the indexes on this table.
     *
     * @return a live list of indexes
     */
    public List<Index> indexes() {
        return indexes;
    }

    /**
     * Returns the lock that makes checking the unique keys of a new row and storing the row one step, so that two
     * writers cannot both find a key free. It is held briefly and never while waiting for a transaction.
     *
     * @return the lock
     */
    public ReentrantLock keyLock() {
        return keyLock;
    }

    /**
     * Returns the counter feeding identity columns.
     *
     * @return the counter, holding {@link #IDENTITY_UNKNOWN} until initialised
     */
    public AtomicLong identity() {
        return identity;
    }

    /**
     * Finds a column by name.
     *
     * @param column the column name
     * @return its position, or -1 if the table has no such column
     */
    public int columnIndex(String column) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equals(column)) {
                return i;
            }
        }
        return -1;
    }

    long catalogTid() {
        return catalogTid;
    }
}
