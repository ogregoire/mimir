package be.imgn.mimir.catalog;

import be.imgn.mimir.DataType;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.storage.HeapFile;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

/** A table: its columns, constraints, storage and indexes. */
public final class Table {

    /** The value of {@link #identity()} before the counter has been initialised. */
    public static final long IDENTITY_UNKNOWN = -1L;

    private static final long VACUUM_MINIMUM = 1000;
    private static final long VACUUM_FRACTION = 5;

    private final String name;
    private final List<Column> columns;
    private final DataType[] types;
    private final List<Expr> checks;
    private final HeapFile heap;
    private volatile long catalogTid;
    private final List<Index> indexes = new CopyOnWriteArrayList<>();
    private final AtomicLong identity = new AtomicLong(IDENTITY_UNKNOWN);
    private final ReentrantLock keyLock = new ReentrantLock();
    private final ReentrantLock vacuumLock = new ReentrantLock();
    private final AtomicLong garbage = new AtomicLong();
    private volatile long versions;
    private volatile @Nullable String primaryKeyIndex;
    private volatile List<ForeignKey> foreignKeys = List.of();
    private volatile Statement.@Nullable CreateTable definition;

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
     * Returns the lock that keeps two vacuums of the table from running at once.
     *
     * @return the lock
     */
    public ReentrantLock vacuumLock() {
        return vacuumLock;
    }

    /** Counts one more row version that was deleted or replaced and will be garbage once nobody sees it. */
    public void addGarbage() {
        garbage.incrementAndGet();
    }

    /**
     * Tells whether enough versions were deleted since the last vacuum to make another one worthwhile: at least
     * {@value #VACUUM_MINIMUM}, and a fifth of what the table held then.
     *
     * @return whether the table should be vacuumed
     */
    public boolean vacuumDue() {
        return garbage.get() >= Math.max(VACUUM_MINIMUM, versions / VACUUM_FRACTION);
    }

    /**
     * Records that the table was vacuumed.
     *
     * @param remaining the number of row versions it still holds
     */
    public void vacuumed(long remaining) {
        versions = remaining;
        garbage.set(0);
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

    /**
     * Returns the name of the index that enforces the primary key.
     *
     * @return the index name, or null if the table has no primary key
     */
    public @Nullable String primaryKeyIndex() {
        return primaryKeyIndex;
    }

    /** Records which index enforces the primary key, and returns this. */
    Table primaryKeyIndex(@Nullable String index) {
        primaryKeyIndex = index;
        return this;
    }

    /**
     * Returns the definition of the table in its canonical form, every constraint named.
     *
     * @return the {@code CREATE TABLE} that describes the table as it is
     */
    public Statement.CreateTable definition() {
        return Objects.requireNonNull(definition);
    }

    Table definition(Statement.CreateTable canonical) {
        definition = canonical;
        return this;
    }

    /**
     * Returns the foreign keys this table holds.
     *
     * @return the keys that reference other tables, or this one
     */
    public List<ForeignKey> foreignKeys() {
        return foreignKeys;
    }

    void foreignKeys(List<ForeignKey> keys) {
        foreignKeys = keys;
    }

    long catalogTid() {
        return catalogTid;
    }

    /** Records where the catalog row of the object lives after it was stored again. */
    void catalogTid(long tid) {
        catalogTid = tid;
    }
}
