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

/** A validated {@code CREATE TABLE}: columns, checks, and the keys that need a unique index. */
final class TableDefinition {

    private static final String PRIMARY_SUFFIX = "_pkey";

    private final String name;
    private final List<Column> columns = new ArrayList<>();
    private final List<Expr> checks = new ArrayList<>();
    private final List<Key> keys = new ArrayList<>();
    private final List<Statement.ForeignKey> foreignKeys = new ArrayList<>();
    private boolean hasPrimaryKey;

    private TableDefinition(String name) {
        this.name = name;
    }

    static TableDefinition of(String name, Statement.CreateTable definition) {
        TableDefinition result = new TableDefinition(name);
        Set<String> names = new HashSet<>();
        Set<String> notNull = primaryKeyColumns(definition);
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

    /** The foreign keys as declared, those of columns first; they are resolved once the table's indexes exist. */
    List<Statement.ForeignKey> foreignKeys() {
        return foreignKeys;
    }

    Table build(HeapFile heap, long catalogTid) {
        return new Table(name, columns, checks, heap, catalogTid)
                .primaryKeyIndex(hasPrimaryKey ? name + PRIMARY_SUFFIX : null);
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

    private void addColumn(Statement.ColumnDef column, boolean inPrimaryKey) {
        if (column.references() != null) {
            foreignKeys.add(new Statement.ForeignKey(null, List.of(column.name()), column.references()));
        }
        boolean notNull = column.notNull() || column.primaryKey() || column.identity() || inPrimaryKey;
        columns.add(new Column(
                column.name(), column.type(), notNull, column.identity(), column.defaultValue(), column.defaultText()));
        if (column.check() != null) {
            checks.add(column.check());
        }
    }

    private void addColumnKeys(Statement.ColumnDef column) {
        if (column.primaryKey()) {
            addPrimaryKey(List.of(column.name()));
        }
        if (column.unique()) {
            addKey(name + "_" + column.name() + "_key", List.of(column.name()));
        }
    }

    private void addConstraint(Statement.TableConstraint constraint) {
        if (constraint instanceof Statement.PrimaryKey key) {
            addPrimaryKey(key.columns());
        } else if (constraint instanceof Statement.Unique unique) {
            String keyName =
                    unique.name() != null ? unique.name() : name + "_" + String.join("_", unique.columns()) + "_key";
            addKey(keyName, unique.columns());
        } else if (constraint instanceof Statement.Check check) {
            checks.add(check.condition());
        } else {
            foreignKeys.add((Statement.ForeignKey) constraint);
        }
    }

    private void addPrimaryKey(List<String> keyColumns) {
        if (hasPrimaryKey) {
            throw new MimirException(
                    SqlState.INVALID_TABLE_DEFINITION,
                    "multiple primary keys for table \"" + name + "\" are not allowed");
        }
        hasPrimaryKey = true;
        addKey(name + PRIMARY_SUFFIX, keyColumns);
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
