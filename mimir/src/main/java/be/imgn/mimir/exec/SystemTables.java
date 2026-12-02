package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.catalog.Column;
import be.imgn.mimir.catalog.ForeignKey;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.QualifiedName;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The read-only tables that describe the schema: {@code information_schema.tables}, {@code information_schema.columns},
 * {@code mimir_catalog.index_columns} and {@code mimir_catalog.foreign_keys}.
 *
 * <p>Their rows are computed from the catalog when a statement starts reading them, while it holds the schema lock.
 */
final class SystemTables {

    private static final String CATALOG_NAME = "mimir";
    private static final DataType TEXT = DataType.of(TypeKind.TEXT);
    private static final DataType INTEGER = DataType.of(TypeKind.INTEGER);
    private static final DataType BOOLEAN = DataType.of(TypeKind.BOOLEAN);
    private static final String YES = "YES";
    private static final String NO = "NO";
    private static final Map<TypeKind, String> TYPE_NAMES = new EnumMap<>(TypeKind.class);
    private static final Map<String, Definition> TABLES = Map.of(
            "information_schema.tables",
            new Definition(
                    List.of("table_catalog", "table_schema", "table_name", "table_type"),
                    List.of(TEXT, TEXT, TEXT, TEXT),
                    SystemTables::tables),
            "information_schema.columns",
            new Definition(
                    List.of(
                            "table_catalog",
                            "table_schema",
                            "table_name",
                            "column_name",
                            "ordinal_position",
                            "column_default",
                            "is_nullable",
                            "data_type",
                            "character_maximum_length",
                            "numeric_precision",
                            "numeric_scale",
                            "is_identity"),
                    List.of(TEXT, TEXT, TEXT, TEXT, INTEGER, TEXT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT),
                    SystemTables::columns),
            "mimir_catalog.index_columns",
            new Definition(
                    List.of(
                            "table_name",
                            "index_name",
                            "is_unique",
                            "is_primary",
                            "ordinal_position",
                            "column_name",
                            "is_descending"),
                    List.of(TEXT, TEXT, BOOLEAN, BOOLEAN, INTEGER, TEXT, BOOLEAN),
                    SystemTables::indexColumns),
            "mimir_catalog.foreign_keys",
            new Definition(
                    List.of(
                            "constraint_name",
                            "table_name",
                            "column_name",
                            "ordinal_position",
                            "referenced_table_name",
                            "referenced_column_name",
                            "referenced_index_name",
                            "update_rule",
                            "delete_rule"),
                    List.of(TEXT, TEXT, TEXT, INTEGER, TEXT, TEXT, TEXT, TEXT, TEXT),
                    SystemTables::foreignKeys));

    static {
        TYPE_NAMES.put(TypeKind.BOOLEAN, "boolean");
        TYPE_NAMES.put(TypeKind.SMALLINT, "smallint");
        TYPE_NAMES.put(TypeKind.INTEGER, "integer");
        TYPE_NAMES.put(TypeKind.BIGINT, "bigint");
        TYPE_NAMES.put(TypeKind.REAL, "real");
        TYPE_NAMES.put(TypeKind.DOUBLE, "double precision");
        TYPE_NAMES.put(TypeKind.NUMERIC, "numeric");
        TYPE_NAMES.put(TypeKind.TEXT, "text");
        TYPE_NAMES.put(TypeKind.BYTEA, "bytea");
        TYPE_NAMES.put(TypeKind.DATE, "date");
        TYPE_NAMES.put(TypeKind.TIME, "time");
        TYPE_NAMES.put(TypeKind.TIMESTAMP, "timestamp");
        TYPE_NAMES.put(TypeKind.TIMESTAMPTZ, "timestamptz");
        TYPE_NAMES.put(TypeKind.UUID, "uuid");
    }

    private SystemTables() {}

    /**
     * Plans a scan of a system table.
     *
     * @return the plan, or null if the name has no schema and so cannot mean a system table
     * @throws MimirException with SQLSTATE 42P01 if the name has a schema but no such system table exists
     */
    static @Nullable Plan plan(QualifiedName name, Catalog catalog) {
        if (name.schema() == null || Catalog.DEFAULT_SCHEMA.equals(name.schema())) {
            return null;
        }
        Definition definition = TABLES.get(name.schema() + "." + name.name());
        if (definition == null) {
            throw new MimirException(SqlState.UNDEFINED_TABLE, "relation \"" + name + "\" does not exist");
        }
        return new Plan(
                new Listing(name.toString(), () -> definition.rows().apply(catalog)),
                definition.names(),
                definition.types());
    }

    private static List<Table> sorted(Catalog catalog) {
        List<Table> tables = new ArrayList<>(catalog.tables());
        tables.sort(Comparator.comparing(Table::name));
        return tables;
    }

    private static List<Object[]> tables(Catalog catalog) {
        List<Object[]> rows = new ArrayList<>();
        for (Table table : sorted(catalog)) {
            rows.add(new Object[] {CATALOG_NAME, Catalog.DEFAULT_SCHEMA, table.name(), "BASE TABLE"});
        }
        return rows;
    }

    private static List<Object[]> columns(Catalog catalog) {
        List<Object[]> rows = new ArrayList<>();
        for (Table table : sorted(catalog)) {
            long position = 0;
            for (Column column : table.columns()) {
                DataType type = column.type();
                boolean text = type.kind() == TypeKind.TEXT;
                boolean numeric = type.kind() == TypeKind.NUMERIC && type.precision() != DataType.UNLIMITED;
                rows.add(new Object[] {
                    CATALOG_NAME,
                    Catalog.DEFAULT_SCHEMA,
                    table.name(),
                    column.name(),
                    ++position,
                    column.defaultText(),
                    column.notNull() ? NO : YES,
                    typeName(type),
                    text && type.precision() != DataType.UNLIMITED ? (Long) (long) type.precision() : null,
                    numeric ? (Long) (long) type.precision() : null,
                    numeric ? (Long) (long) type.scale() : null,
                    column.identity() ? YES : NO
                });
            }
        }
        return rows;
    }

    /** The SQL name of a type; text with a length limit is {@code varchar}. */
    private static String typeName(DataType type) {
        if (type.kind() == TypeKind.TEXT && type.precision() != DataType.UNLIMITED) {
            return "varchar";
        }
        return TYPE_NAMES.getOrDefault(type.kind(), "unknown");
    }

    private static List<Object[]> indexColumns(Catalog catalog) {
        List<Object[]> rows = new ArrayList<>();
        for (Table table : sorted(catalog)) {
            List<Index> indexes = new ArrayList<>(table.indexes());
            indexes.sort(Comparator.comparing(Index::name));
            for (Index index : indexes) {
                boolean primary = index.name().equals(table.primaryKeyIndex());
                for (int i = 0; i < index.width(); i++) {
                    rows.add(new Object[] {
                        table.name(),
                        index.name(),
                        index.unique(),
                        primary,
                        (long) i + 1,
                        table.columns().get(index.column(i)).name(),
                        index.descending(i)
                    });
                }
            }
        }
        return rows;
    }

    private static List<Object[]> foreignKeys(Catalog catalog) {
        List<Object[]> rows = new ArrayList<>();
        for (Table table : sorted(catalog)) {
            List<ForeignKey> keys = new ArrayList<>(catalog.foreignKeys(table));
            keys.sort(Comparator.comparing(ForeignKey::name));
            for (ForeignKey key : keys) {
                Table referenced = Objects.requireNonNull(catalog.table(key.referencedTable()));
                for (int i = 0; i < key.width(); i++) {
                    rows.add(new Object[] {
                        key.name(),
                        table.name(),
                        table.columns().get(key.column(i)).name(),
                        (long) i + 1,
                        referenced.name(),
                        referenced.columns().get(key.referencedColumn(i)).name(),
                        key.referencedIndex(),
                        key.onUpdate().sql(),
                        key.onDelete().sql()
                    });
                }
            }
        }
        return rows;
    }

    /**
     * What a system table looks like and how its rows are computed.
     *
     * @param names the column names
     * @param types the column types
     * @param rows computes the rows from the catalog
     */
    private record Definition(List<String> names, List<DataType> types, Function<Catalog, List<Object[]>> rows) {}

    /** Produces the rows of a system table, computed when the operator is opened. */
    private static final class Listing implements Operator {
        private final String name;
        private final Supplier<List<Object[]>> source;
        private Iterator<Object[]> rows = List.<Object[]>of().iterator();

        Listing(String name, Supplier<List<Object[]>> source) {
            this.name = name;
            this.source = source;
        }

        @Override
        public void open(ExecContext context) {
            rows = source.get().iterator();
        }

        @Override
        public Object @Nullable [] next() {
            return rows.hasNext() ? rows.next() : null;
        }

        @Override
        public void close() {
            rows = List.<Object[]>of().iterator();
        }

        @Override
        public void explain(StringBuilder out, int depth) {
            out.append("  ".repeat(depth)).append("System Table ").append(name).append('\n');
        }
    }
}
