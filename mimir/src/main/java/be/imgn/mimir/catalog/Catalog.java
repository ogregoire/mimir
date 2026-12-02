package be.imgn.mimir.catalog;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.QualifiedName;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.sql.parse.SqlParser;
import be.imgn.mimir.storage.BTree;
import be.imgn.mimir.storage.BufferPool;
import be.imgn.mimir.storage.Frame;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.storage.HeapFile;
import be.imgn.mimir.storage.Mem;
import be.imgn.mimir.storage.Page;
import be.imgn.mimir.tx.TxManager;
import be.imgn.mimir.type.RowCodec;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

/**
 * The set of tables and indexes of a database, and its on-disk record.
 *
 * <p>Page 0 is the meta page: a magic number, the format version and the head page of the catalog heap. The catalog
 * heap holds one row per object: its kind, name, root page and defining SQL. Lookups are thread-safe; changes must be
 * serialised by the caller.
 */
public final class Catalog {

    /** The only schema that exists. */
    public static final String DEFAULT_SCHEMA = "public";

    private static final long MAGIC = 0x014244_52494D494DL;
    private static final int FORMAT_VERSION = 3;
    private static final long MAGIC_OFFSET = Page.HEADER_SIZE;
    private static final long VERSION_OFFSET = MAGIC_OFFSET + Long.BYTES;
    private static final long HEAD_OFFSET = VERSION_OFFSET + Long.BYTES;
    private static final long NEXT_XID_OFFSET = HEAD_OFFSET + Long.BYTES;
    private static final String KIND_TABLE = "table";
    private static final String KIND_INDEX = "index";
    private static final int ROW_KIND = 0;
    private static final int ROW_ROOT = 2;
    private static final int ROW_SQL = 3;
    private static final DataType[] ROW_TYPES = {
        DataType.of(TypeKind.TEXT), DataType.of(TypeKind.TEXT), DataType.of(TypeKind.BIGINT), DataType.of(TypeKind.TEXT)
    };

    private final BufferPool pool;
    private final HeapFile heap;
    private final Map<String, Table> tables = new ConcurrentHashMap<>();
    private final Map<String, Index> indexes = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    private final long nextXid;

    private Catalog(BufferPool pool, HeapFile heap, long nextXid) {
        this.pool = pool;
        this.heap = heap;
        this.nextXid = nextXid;
    }

    /**
     * Opens the catalog of a database, creating it if the store is empty.
     *
     * @param pool the buffer pool of the database
     * @param pageCount the number of pages the store holds
     * @return the catalog
     * @throws MimirException if the store is not a Mimir database of a supported format
     */
    public static Catalog open(BufferPool pool, long pageCount) {
        if (pageCount == 0) {
            return bootstrap(pool);
        }
        Frame meta = pool.pin(0);
        long magic;
        int version;
        long head;
        long nextXid;
        meta.lockShared();
        try {
            magic = meta.data().get(Mem.LONG, MAGIC_OFFSET);
            version = meta.data().get(Mem.INT, VERSION_OFFSET);
            head = meta.data().get(Mem.LONG, HEAD_OFFSET);
            nextXid = meta.data().get(Mem.LONG, NEXT_XID_OFFSET);
        } finally {
            meta.unlockShared();
            meta.unpin();
        }
        if (magic != MAGIC) {
            throw new MimirException(SqlState.DATA_CORRUPTED, "not a Mimir database");
        }
        if (version != FORMAT_VERSION) {
            throw new MimirException(SqlState.FEATURE_NOT_SUPPORTED, "unsupported database format version " + version);
        }
        Catalog catalog = new Catalog(pool, HeapFile.open(pool, head), nextXid);
        catalog.load();
        return catalog;
    }

    /**
     * Returns the unqualified name of an object, checking that its schema exists.
     *
     * @param name a possibly qualified name
     * @return the object name
     * @throws MimirException if the name is qualified by a schema other than {@value #DEFAULT_SCHEMA}
     */
    public static String localName(QualifiedName name) {
        if (name.schema() != null && !DEFAULT_SCHEMA.equals(name.schema())) {
            throw new MimirException(SqlState.INVALID_SCHEMA_NAME, "schema \"" + name.schema() + "\" does not exist");
        }
        return name.name();
    }

    /**
     * Finds a table.
     *
     * @param name the table name
     * @return the table, or null if there is none
     */
    public @Nullable Table table(String name) {
        return tables.get(name);
    }

    /**
     * Finds an index.
     *
     * @param name the index name
     * @return the index, or null if there is none
     */
    public @Nullable Index index(String name) {
        return indexes.get(name);
    }

    /**
     * Finds a table that must exist.
     *
     * @param name the possibly qualified table name
     * @return the table
     * @throws MimirException with SQLSTATE 42P01 if there is no such table
     */
    public Table requireTable(QualifiedName name) {
        Table table = tables.get(localName(name));
        if (table == null) {
            throw new MimirException(SqlState.UNDEFINED_TABLE, "relation \"" + name + "\" does not exist");
        }
        return table;
    }

    /**
     * Creates a table and the indexes implied by its primary key and unique constraints.
     *
     * @param definition the parsed {@code CREATE TABLE}
     * @param sql the text of that statement
     * @return the new table
     * @throws MimirException if the name is taken or the definition is invalid
     */
    public Table createTable(Statement.CreateTable definition, String sql) {
        String name = localName(definition.name());
        requireFree(name);
        TableDefinition parsed = TableDefinition.of(name, definition);
        HeapFile tableHeap = HeapFile.create(pool);
        long tid = record(KIND_TABLE, name, tableHeap.headPage(), sql);
        Table table = parsed.build(tableHeap, tid);
        tables.put(name, table);
        generation.incrementAndGet();
        for (TableDefinition.Key key : parsed.keys()) {
            createIndex(key.indexName(), table, key.columns(), new boolean[key.columns().length], true);
        }
        return table;
    }

    /**
     * Creates an empty index. The caller fills it with the existing rows.
     *
     * @param name the index name
     * @param table the indexed table
     * @param columns the positions of the indexed columns
     * @param descending for each indexed column, whether it is ordered descending
     * @param unique whether the index enforces uniqueness
     * @return the new index, already attached to the table
     * @throws MimirException if the name is taken
     */
    public Index createIndex(String name, Table table, int[] columns, boolean[] descending, boolean unique) {
        requireFree(name);
        BTree tree = BTree.create(pool);
        StringBuilder sql = new StringBuilder(unique ? "CREATE UNIQUE INDEX " : "CREATE INDEX ");
        sql.append(quote(name)).append(" ON ").append(quote(table.name())).append(" (");
        for (int i = 0; i < columns.length; i++) {
            sql.append(i == 0 ? "" : ", ")
                    .append(quote(table.columns().get(columns[i]).name()));
            sql.append(descending[i] ? " DESC" : "");
        }
        long tid = record(KIND_INDEX, name, tree.rootPage(), sql.append(')').toString());
        Index index = new Index(name, table.name(), columns, descending, unique, tree, tid);
        indexes.put(name, index);
        table.indexes().add(index);
        generation.incrementAndGet();
        return index;
    }

    /**
     * Removes a table and its indexes.
     *
     * @param table the table to drop
     */
    public void dropTable(Table table) {
        for (Index index : List.copyOf(table.indexes())) {
            dropIndex(index);
        }
        heap.delete(table.catalogTid());
        tables.remove(table.name());
        generation.incrementAndGet();
    }

    /**
     * Returns every table.
     *
     * @return the tables, in no particular order
     */
    public Collection<Table> tables() {
        return List.copyOf(tables.values());
    }

    /**
     * Returns the first transaction id not used when the database was last running.
     *
     * @return the id to hand out first; every row version stored before has a lower one
     */
    public long nextXid() {
        return nextXid;
    }

    /**
     * Records in the meta page that transaction ids below a limit may now be in use.
     *
     * @param limit the id to start from when the database is next opened
     */
    public void reserveXids(long limit) {
        Frame meta = pool.pin(0);
        meta.lockExclusive();
        try {
            meta.data().set(Mem.LONG, NEXT_XID_OFFSET, limit);
            meta.markDirty();
        } finally {
            meta.unlockExclusive();
            meta.unpin();
        }
    }

    /**
     * Returns a number that changes whenever a table or an index is created or dropped, so that what was derived from
     * the catalog can be told to be out of date.
     *
     * @return the current generation
     */
    public long generation() {
        return generation.get();
    }

    /**
     * Removes an index.
     *
     * @param index the index to drop
     */
    public void dropIndex(Index index) {
        heap.delete(index.catalogTid());
        indexes.remove(index.name());
        generation.incrementAndGet();
        Table table = tables.get(index.table());
        if (table != null) {
            table.indexes().remove(index);
        }
    }

    private static Catalog bootstrap(BufferPool pool) {
        Frame meta = pool.allocate();
        try {
            HeapFile heap = HeapFile.create(pool);
            meta.lockExclusive();
            Page.init(meta.data(), Page.TYPE_META);
            meta.data().set(Mem.LONG, MAGIC_OFFSET, MAGIC);
            meta.data().set(Mem.INT, VERSION_OFFSET, FORMAT_VERSION);
            meta.data().set(Mem.LONG, HEAD_OFFSET, heap.headPage());
            meta.data().set(Mem.LONG, NEXT_XID_OFFSET, TxManager.FIRST_XID);
            meta.markDirty();
            meta.unlockExclusive();
            return new Catalog(pool, heap, TxManager.FIRST_XID);
        } finally {
            meta.unpin();
        }
    }

    private void requireFree(String name) {
        if (tables.containsKey(name) || indexes.containsKey(name)) {
            throw new MimirException(SqlState.DUPLICATE_TABLE, "relation \"" + name + "\" already exists");
        }
    }

    private long record(String kind, String name, long root, String sql) {
        byte[] row = RowCodec.encode(new Object[] {kind, name, root, sql}, ROW_TYPES, 0);
        return heap.insert(MemorySegment.ofArray(row));
    }

    /** Rebuilds the in-memory catalog from the catalog heap: tables first, then their indexes. */
    private void load() {
        List<Object[]> indexRows = new ArrayList<>();
        List<Long> indexTids = new ArrayList<>();
        HeapCursor cursor = heap.cursor();
        while (cursor.next()) {
            Object[] row = RowCodec.decode(cursor.page(), cursor.offset(), cursor.length(), ROW_TYPES);
            if (KIND_TABLE.equals(row[ROW_KIND])) {
                loadTable(row, cursor.tid());
            } else {
                indexRows.add(row);
                indexTids.add(cursor.tid());
            }
        }
        for (int i = 0; i < indexRows.size(); i++) {
            loadIndex(indexRows.get(i), indexTids.get(i));
        }
    }

    private void loadTable(Object[] row, long tid) {
        Statement.CreateTable definition = (Statement.CreateTable) SqlParser.parse((String) row[ROW_SQL]);
        String name = localName(definition.name());
        HeapFile tableHeap = HeapFile.open(pool, (Long) row[ROW_ROOT]);
        tables.put(name, TableDefinition.of(name, definition).build(tableHeap, tid));
    }

    private void loadIndex(Object[] row, long tid) {
        Statement.CreateIndex definition = (Statement.CreateIndex) SqlParser.parse((String) row[ROW_SQL]);
        Table table = requireTable(definition.table());
        int[] columns = new int[definition.columns().size()];
        boolean[] descending = new boolean[columns.length];
        for (int i = 0; i < columns.length; i++) {
            columns[i] = table.columnIndex(definition.columns().get(i).name());
            descending[i] = definition.columns().get(i).descending();
        }
        String name = Objects.requireNonNull(definition.name());
        BTree tree = BTree.open(pool, (Long) row[ROW_ROOT]);
        Index index = new Index(name, table.name(), columns, descending, definition.unique(), tree, tid);
        indexes.put(name, index);
        table.indexes().add(index);
    }

    private static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}
