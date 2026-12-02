package be.imgn.mimir.catalog;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.storage.HeapFile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A validated {@code CREATE TABLE}: columns, checks, the keys that need a unique index, and foreign keys, every
 * constraint with a name.
 */
final class TableDefinition {

    private static final String PRIMARY_SUFFIX = "_pkey";

    private final Statement.CreateTable source;
    private final String name;
    private final List<Column> columns = new ArrayList<>();
    private final List<Statement.Check> checks = new ArrayList<>();
    private final List<Key> keys = new ArrayList<>();
    private final List<Statement.ForeignKey> foreignKeys = new ArrayList<>();
    private final Set<String> constraintNames = new HashSet<>();
    private @Nullable String primaryKey;

    private TableDefinition(String name, Statement.CreateTable source) {
        this.name = name;
        this.source = source;
    }

    static TableDefinition of(String name, Statement.CreateTable definition) {
        TableDefinition result = new TableDefinition(name, definition);
        Set<String> names = new HashSet<>();
        Set<String> notNull = primaryKeyColumns(definition);
        for (Statement.TableConstraint constraint : definition.constraints()) {
            result.reserve(constraint);
        }
        for (Statement.ColumnDef column : definition.columns()) {
            if (!names.add(column.name())) {
                throw new MimirException(
                        SqlState.DUPLICATE_COLUMN, "column \"" + column.name() + "\" specified more than once");
            }
            result.addColumn(column, notNull.contains(column.name()));
        }
        for (Statement.ColumnDef column : definition.columns()) {
            result.addColumnKeys(column);
        }
        for (Statement.TableConstraint constraint : definition.constraints()) {
            result.addConstraint(constraint);
        }
        return result;
    }

    List<Key> keys() {
        return keys;
    }

    /** The foreign keys, named, those of columns first; they are resolved once the table's indexes exist. */
    List<Statement.ForeignKey> foreignKeys() {
        return foreignKeys;
    }

    Table build(HeapFile heap, long catalogTid) {
        List<Expr> conditions = new ArrayList<>();
        checks.forEach(check -> conditions.add(check.condition()));
        return new Table(name, columns, conditions, heap, catalogTid)
                .primaryKeyIndex(primaryKey)
                .definition(canonical());
    }

    /**
     * The definition in the one form it is stored in after an alteration: columns with their type, nullability,
     * identity and default only, and every key, check and foreign key as a named table constraint.
     */
    Statement.CreateTable canonical() {
        List<Statement.ColumnDef> definitions = new ArrayList<>();
        for (Column column : columns) {
            definitions.add(new Statement.ColumnDef(
                    column.name(),
                    column.type(),
                    column.notNull(),
                    false,
                    false,
                    column.identity(),
                    column.defaultValue(),
                    column.defaultText(),
                    null,
                    null));
        }
        List<Statement.TableConstraint> constraints = new ArrayList<>();
        for (Key key : keys) {
            List<String> names = new ArrayList<>();
            for (int position : key.columns()) {
                names.add(columns.get(position).name());
            }
            constraints.add(
                    key.indexName().equals(primaryKey)
                            ? new Statement.PrimaryKey(key.indexName(), names)
                            : new Statement.Unique(key.indexName(), names));
        }
        constraints.addAll(checks);
        constraints.addAll(foreignKeys);
        return new Statement.CreateTable(source.name(), false, definitions, constraints, source.position());
    }

    private static Set<String> primaryKeyColumns(Statement.CreateTable definition) {
        Set<String> result = new HashSet<>();
        for (Statement.TableConstraint constraint : definition.constraints()) {
            if (constraint instanceof Statement.PrimaryKey key) {
                result.addAll(key.columns());
            }
        }
        return result;
    }

    /** Takes note of the names given to table constraints, so that generated names avoid them. */
    private void reserve(Statement.TableConstraint constraint) {
        String given = switch (constraint) {
            case Statement.PrimaryKey key -> key.name();
            case Statement.Unique key -> key.name();
            case Statement.Check check -> check.name();
            case Statement.ForeignKey key -> key.name();
        };
        if (given != null && !constraintNames.add(given)) {
            throw new MimirException(
                    SqlState.DUPLICATE_OBJECT,
                    "constraint \"" + given + "\" for relation \"" + name + "\" already exists");
        }
    }

    /** Returns the name given to a constraint, or else a free one made of the table name, a middle and a suffix. */
    private String named(@Nullable String given, String middle, String suffix) {
        if (given != null) {
            return given;
        }
        String base = name + (middle.isEmpty() ? "" : "_" + middle) + suffix;
        String candidate = base;
        for (int i = 1; !constraintNames.add(candidate); i++) {
            candidate = base + i;
        }
        return candidate;
    }

    private void addColumn(Statement.ColumnDef column, boolean inPrimaryKey) {
        boolean notNull = column.notNull() || column.primaryKey() || column.identity() || inPrimaryKey;
        columns.add(new Column(
                column.name(), column.type(), notNull, column.identity(), column.defaultValue(), column.defaultText()));
    }

    private void addColumnKeys(Statement.ColumnDef column) {
        List<String> own = List.of(column.name());
        if (column.primaryKey()) {
            addPrimaryKey(null, own);
        }
        if (column.unique()) {
            addKey(named(null, column.name(), "_key"), own);
        }
        if (column.check() != null) {
            checks.add(new Statement.Check(named(null, column.name(), "_check"), column.check()));
        }
        if (column.references() != null) {
            foreignKeys.add(new Statement.ForeignKey(named(null, column.name(), "_fkey"), own, column.references()));
        }
    }

    private void addConstraint(Statement.TableConstraint constraint) {
        switch (constraint) {
            case Statement.PrimaryKey key -> addPrimaryKey(key.name(), key.columns());
            case Statement.Unique unique ->
                addKey(named(unique.name(), String.join("_", unique.columns()), "_key"), unique.columns());
            case Statement.Check check ->
                checks.add(new Statement.Check(named(check.name(), "", "_check"), check.condition()));
            case Statement.ForeignKey key ->
                foreignKeys.add(new Statement.ForeignKey(
                        named(key.name(), String.join("_", key.columns()), "_fkey"), key.columns(), key.references()));
        }
    }

    private void addPrimaryKey(@Nullable String given, List<String> keyColumns) {
        if (primaryKey != null) {
            throw new MimirException(
                    SqlState.INVALID_TABLE_DEFINITION,
                    "multiple primary keys for table \"" + name + "\" are not allowed");
        }
        primaryKey = named(given, "", PRIMARY_SUFFIX);
        addKey(primaryKey, keyColumns);
    }

    private void addKey(String indexName, List<String> keyColumns) {
        int[] positions = new int[keyColumns.size()];
        for (int i = 0; i < positions.length; i++) {
            positions[i] = position(keyColumns.get(i));
        }
        keys.add(new Key(indexName, positions));
    }

    private int position(String column) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equals(column)) {
                return i;
            }
        }
        throw new MimirException(SqlState.UNDEFINED_COLUMN, "column \"" + column + "\" named in key does not exist");
    }

    /** A primary key or unique constraint, enforced by a unique index. */
    static final class Key {
        private final String indexName;
        private final int[] columns;

        Key(String indexName, int[] columns) {
            this.indexName = indexName;
            this.columns = columns;
        }

        String indexName() {
            return indexName;
        }

        int[] columns() {
            return columns;
        }
    }
}
