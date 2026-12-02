package be.imgn.mimir.catalog;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.QualifiedName;
import be.imgn.mimir.sql.ast.SqlPrinter;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.sql.parse.SqlParser;
import be.imgn.mimir.storage.BTree;
import be.imgn.mimir.storage.BufferPool;
import be.imgn.mimir.storage.Frame;
import be.imgn.mimir.storage.HeapCursor;
import be.imgn.mimir.storage.HeapFile;
import be.imgn.mimir.storage.Mem;
import be.imgn.mimir.storage.Page;
import be.imgn.mimir.tx.RemoveVersion;
import be.imgn.mimir.tx.RestoreTuple;
import be.imgn.mimir.tx.Transaction;
import be.imgn.mimir.tx.TxManager;
import be.imgn.mimir.tx.Undo;
import be.imgn.mimir.tx.UndoNote;
import be.imgn.mimir.type.RowCodec;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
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
    private volatile Keys keys = new Keys(-1, Map.of(), Map.of());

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
     * @param transaction the transaction of the statement; the table disappears again unless it commits
     * @return the new table
     * @throws MimirException if the name is taken or the definition is invalid
     */
    public Table createTable(Statement.CreateTable definition, String sql, Transaction transaction) {
        String name = localName(definition.name());
        requireFree(name);
        TableDefinition parsed = TableDefinition.of(name, definition);
        HeapFile tableHeap = HeapFile.create(pool);
        long tid = record(new Object[] {KIND_TABLE, name, tableHeap.headPage(), sql}, transaction);
        Table table = parsed.build(tableHeap, tid);
        tables.put(name, table);
        generation.incrementAndGet();
        transaction.log(new Unrecord(tid, () -> tables.remove(name)));
        for (TableDefinition.Key key : parsed.keys()) {
            boolean[] ascending = new boolean[key.columns().length];
            createIndex(key.indexName(), table, key.columns(), ascending, true, transaction);
        }
        ForeignKeys.resolve(table, parsed.foreignKeys(), tables::get);
        generation.incrementAndGet();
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
     * @param transaction the transaction of the statement; the index disappears again unless it commits
     * @return the new index, already attached to the table
     * @throws MimirException if the name is taken
     */
    public Index createIndex(
            String name, Table table, int[] columns, boolean[] descending, boolean unique, Transaction transaction) {
        Index index = new Index(name, table.name(), columns, descending, unique, BTree.create(pool), 0);
        return recordIndex(index, table, transaction);
    }

    /** Records an index over a tree that exists, and attaches it to its table. */
    private Index recordIndex(Index described, Table table, Transaction transaction) {
        String name = described.name();
        requireFree(name);
        BTree tree = described.tree();
        boolean unique = described.unique();
        int width = described.width();
        StringBuilder sql = new StringBuilder(unique ? "CREATE UNIQUE INDEX " : "CREATE INDEX ");
        sql.append(quote(name)).append(" ON ").append(quote(table.name())).append(" (");
        int[] columns = new int[width];
        boolean[] descending = new boolean[width];
        for (int i = 0; i < width; i++) {
            columns[i] = described.column(i);
            descending[i] = described.descending(i);
            sql.append(i == 0 ? "" : ", ")
                    .append(quote(table.columns().get(columns[i]).name()));
            sql.append(descending[i] ? " DESC" : "");
        }
        Object[] row = {KIND_INDEX, name, tree.rootPage(), sql.append(')').toString()};
        long tid = record(row, transaction);
        Index index = new Index(name, table.name(), columns, descending, unique, tree, tid);
        indexes.put(name, index);
        table.indexes().add(index);
        generation.incrementAndGet();
        transaction.log(new Unrecord(tid, () -> {
            indexes.remove(name);
            table.indexes().remove(index);
        }));
        return index;
    }

    /**
     * Creates an empty heap, for the rows of a table that is being written again.
     *
     * @return the heap
     */
    public HeapFile createHeap() {
        return HeapFile.create(pool);
    }

    /**
     * Replaces a table by what an alteration makes of it. The rows stay where they are, or are those of another heap
     * that the caller has filled in the new layout; in that case every index is created empty for the caller to fill.
     *
     * @param old the table as it is
     * @param change what becomes of it
     * @param heap the heap of the altered table: that of {@code old}, or a new one
     * @param moved for every column of {@code old}, its position in the altered table, or -1 if it is dropped
     * @param transaction the transaction of the statement; the table is as before unless it commits
     * @return the altered table and the indexes the caller must fill
     * @throws MimirException if the new definition is not valid or a name it needs is taken
     */
    public Altered alter(Table old, Alteration change, HeapFile heap, int[] moved, Transaction transaction) {
        String name = localName(change.definition().name());
        TableDefinition parsed = TableDefinition.of(name, change.definition());
        erase(old.catalogTid(), transaction, tid -> {
            old.catalogTid(tid);
            tables.put(old.name(), old);
        });
        tables.remove(old.name());
        List<Index> previous = List.copyOf(old.indexes());
        for (Index index : previous) {
            erase(index.catalogTid(), transaction, tid -> {
                index.catalogTid(tid);
                indexes.put(index.name(), index);
            });
            indexes.remove(index.name());
        }
        requireFree(name);
        String sql = SqlPrinter.createTable(parsed.canonical());
        long tid = record(new Object[] {KIND_TABLE, name, heap.headPage(), sql}, transaction);
        Table table = parsed.build(heap, tid).inherit(old);
        tables.put(name, table);
        transaction.log(new Unrecord(tid, () -> tables.remove(name, table)));
        List<Index> empty = reindex(old, table, parsed, change, moved, transaction);
        change.others().forEach((other, definition) -> redefine(other, definition, transaction));
        generation.incrementAndGet();
        return new Altered(table, empty);
    }

    /** Gives the altered table the indexes it keeps and the ones its keys need; returns those left to fill. */
    private List<Index> reindex(
            Table old, Table table, TableDefinition parsed, Alteration change, int[] moved, Transaction transaction) {
        Set<String> keys = new HashSet<>();
        parsed.keys().forEach(key -> keys.add(key.indexName()));
        Set<String> wereKeys = keyNames(old.definition());
        boolean sameHeap = old.heap() == table.heap();
        List<Index> empty = new ArrayList<>();
        for (Index index : old.indexes()) {
            String name = change.indexName(index.name());
            int[] columns = new int[index.width()];
            boolean[] descending = new boolean[index.width()];
            boolean kept = !wereKeys.contains(index.name()) || keys.contains(name);
            for (int i = 0; i < columns.length; i++) {
                columns[i] = moved[index.column(i)];
                descending[i] = index.descending(i);
                kept &= columns[i] >= 0;
            }
            if (kept) {
                keys.remove(name);
            }
            if (kept && sameHeap) {
                recordIndex(
                        new Index(name, table.name(), columns, descending, index.unique(), index.tree(), 0),
                        table,
                        transaction);
            } else if (kept) {
                empty.add(createIndex(name, table, columns, descending, index.unique(), transaction));
            }
        }
        for (TableDefinition.Key key : parsed.keys()) {
            if (keys.contains(key.indexName())) {
                boolean[] ascending = new boolean[key.columns().length];
                empty.add(createIndex(key.indexName(), table, key.columns(), ascending, true, transaction));
            }
        }
        return empty;
    }

    private static Set<String> keyNames(Statement.CreateTable definition) {
        Set<String> names = new HashSet<>();
        for (Statement.TableConstraint constraint : definition.constraints()) {
            if (constraint instanceof Statement.PrimaryKey key) {
                names.add(Objects.requireNonNull(key.name()));
            } else if (constraint instanceof Statement.Unique key) {
                names.add(Objects.requireNonNull(key.name()));
            }
        }
        return names;
    }

    /** Stores a new definition for a table whose columns and storage stay as they are. */
    private void redefine(String name, Statement.CreateTable definition, Transaction transaction) {
        Table table = Objects.requireNonNull(tables.get(name));
        Statement.CreateTable before = table.definition();
        Statement.CreateTable canonical = TableDefinition.of(name, definition).canonical();
        erase(table.catalogTid(), transaction, tid -> {
            table.catalogTid(tid);
            table.definition(before);
        });
        Object[] row = {KIND_TABLE, name, table.heap().headPage(), SqlPrinter.createTable(canonical)};
        long tid = record(row, transaction);
        table.catalogTid(tid);
        table.definition(canonical);
        transaction.log(new Unrecord(tid, () -> {}));
    }

    /**
     * Removes a table and its indexes.
     *
     * @param table the table to drop
     * @param transaction the transaction of the statement; the table is back unless it commits
     */
    public void dropTable(Table table, Transaction transaction) {
        for (Index index : List.copyOf(table.indexes())) {
            dropIndex(index, transaction);
        }
        erase(table.catalogTid(), transaction, tid -> {
            table.catalogTid(tid);
            tables.put(table.name(), table);
        });
        tables.remove(table.name());
        generation.incrementAndGet();
    }

    /**
     * Returns the foreign keys a table holds.
     *
     * @param table the referencing table
     * @return the keys that reference other tables, or the table itself
     */
    public List<ForeignKey> foreignKeys(Table table) {
        return keys().held().getOrDefault(table.name(), List.of());
    }

    /**
     * Returns the foreign keys that reference a table, its own included.
     *
     * @param table the referenced table
     * @return the keys, of any table, whose referenced table it is
     */
    public List<ForeignKey> referencing(Table table) {
        return keys().referencing().getOrDefault(table.name(), List.of());
    }

    /** Resolves the foreign keys of every table, once for each state of the catalog. */
    private Keys keys() {
        Keys current = keys;
        long now = generation.get();
        if (current.generation() != now) {
            Map<String, List<ForeignKey>> held = new HashMap<>();
            Map<String, List<ForeignKey>> referencing = new HashMap<>();
            for (Table table : tables.values()) {
                List<ForeignKey> resolved = ForeignKeys.resolve(table, declared(table.definition()), tables::get);
                held.put(table.name(), resolved);
                for (ForeignKey key : resolved) {
                    referencing
                            .computeIfAbsent(key.referencedTable(), name -> new ArrayList<>())
                            .add(key);
                }
            }
            current = new Keys(now, held, referencing);
            keys = current;
        }
        return current;
    }

    /** The foreign keys a definition declares. */
    static List<Statement.ForeignKey> declared(Statement.CreateTable definition) {
        List<Statement.ForeignKey> declared = new ArrayList<>();
        for (Statement.TableConstraint constraint : definition.constraints()) {
            if (constraint instanceof Statement.ForeignKey key) {
                declared.add(key);
            }
        }
        return declared;
    }

    /**
     * Checks that tables can be dropped together: no table outside them may reference one of them.
     *
     * @param dropped the tables a statement drops
     * @throws MimirException with SQLSTATE 2BP01 if another table has a foreign key to one of them
     */
    public void requireDroppable(Collection<Table> dropped) {
        Set<String> names = new HashSet<>();
        dropped.forEach(table -> names.add(table.name()));
        for (Table table : dropped) {
            for (ForeignKey key : referencing(table)) {
                if (!names.contains(key.table())) {
                    throw new MimirException(
                            SqlState.DEPENDENT_OBJECTS_STILL_EXIST,
                            "cannot drop table \"" + table.name() + "\" because constraint \"" + key.name()
                                    + "\" on table \"" + key.table() + "\" depends on it");
                }
            }
        }
    }

    /**
     * Checks that an index can be dropped: no foreign key may rely on it for the key it references.
     *
     * @param index the index a statement drops
     * @throws MimirException with SQLSTATE 2BP01 if a foreign key references the key the index enforces
     */
    public void requireDroppable(Index index) {
        Table table = tables.get(index.table());
        for (ForeignKey key : table == null ? List.<ForeignKey>of() : referencing(table)) {
            if (key.referencedIndex().equals(index.name())) {
                throw new MimirException(
                        SqlState.DEPENDENT_OBJECTS_STILL_EXIST,
                        "cannot drop index \"" + index.name() + "\" because constraint \"" + key.name()
                                + "\" on table \"" + key.table() + "\" depends on it");
            }
        }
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
     * @param transaction the transaction of the statement; the index is back unless it commits
     */
    public void dropIndex(Index index, Transaction transaction) {
        Table table = tables.get(index.table());
        erase(index.catalogTid(), transaction, tid -> {
            index.catalogTid(tid);
            indexes.put(index.name(), index);
            if (table != null) {
                table.indexes().add(index);
            }
        });
        indexes.remove(index.name());
        generation.incrementAndGet();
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

    void requireFree(String name) {
        if (tables.containsKey(name) || indexes.containsKey(name)) {
            throw new MimirException(SqlState.DUPLICATE_TABLE, "relation \"" + name + "\" already exists");
        }
    }

    /** Stores a catalog row, logged so that a crash before the transaction commits removes it again. */
    private long record(Object[] values, Transaction transaction) {
        long xid = transaction.writeXid();
        long head = heap.headPage();
        byte[] row = RowCodec.encode(values, ROW_TYPES, 0);
        return heap.insert(MemorySegment.ofArray(row), tid -> UndoNote.forward(xid, RemoveVersion.encode(head, tid)));
    }

    /** Removes a catalog row, logged so that a crash before the transaction commits stores it again. */
    private void erase(long tid, Transaction transaction, LongConsumer restored) {
        long xid = transaction.writeXid();
        byte[][] row = new byte[1][];
        heap.read(
                tid,
                (page, offset, length) -> row[0] = page.asSlice(offset, length).toArray(ValueLayout.JAVA_BYTE));
        byte[] bytes = Objects.requireNonNull(row[0], "the catalog row of a known object is missing");
        heap.delete(tid, UndoNote.forward(xid, RestoreTuple.encode(heap.headPage(), bytes)));
        transaction.log(new Rerecord(new RestoreTuple(heap, bytes), restored));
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

    /**
     * The outcome of {@link #alter}.
     *
     * @param table the altered table
     * @param empty the indexes that were created empty and must be filled with the table's rows
     */
    public record Altered(Table table, List<Index> empty) {}

    /**
     * The resolved foreign keys, as of a generation of the catalog.
     *
     * @param generation the generation the maps were computed at
     * @param held the keys by the name of the table that holds them
     * @param referencing the keys by the name of the table they reference
     */
    private record Keys(
            long generation, Map<String, List<ForeignKey>> held, Map<String, List<ForeignKey>> referencing) {}

    /** Undoes the creation of an object: its catalog row goes, and it is forgotten in memory. */
    private final class Unrecord implements Undo {
        private final long tid;
        private final Runnable forget;

        Unrecord(long tid, Runnable forget) {
            this.tid = tid;
            this.forget = forget;
        }

        @Override
        public void undo(byte[] compensation) {
            heap.delete(tid, compensation);
            forget.run();
            generation.incrementAndGet();
        }

        @Override
        public byte[] encode() {
            return RemoveVersion.encode(heap.headPage(), tid);
        }
    }

    /** Undoes the dropping of an object: its catalog row is stored again, and it is known in memory again. */
    private final class Rerecord implements Undo {
        private final RestoreTuple row;
        private final LongConsumer restored;

        Rerecord(RestoreTuple row, LongConsumer restored) {
            this.row = row;
            this.restored = restored;
        }

        @Override
        public void undo(byte[] compensation) {
            restored.accept(row.restore(compensation));
            generation.incrementAndGet();
        }

        @Override
        public byte[] encode() {
            return row.encode();
        }
    }
}
