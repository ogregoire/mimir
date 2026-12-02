package be.imgn.mimir.catalog;

import be.imgn.mimir.sql.ast.ReferentialAction;
import be.imgn.mimir.sql.ast.Statement;

/**
 * A foreign key: columns of one table whose values, when none is null, must be the key of a row of another table.
 *
 * <p>The column pairs are held in the key order of the unique index that enforces the referenced key, so that a
 * referencing row's values can be encoded straight into a key of that index.
 */
public final class ForeignKey {

    private final String name;
    private final String table;
    private final int[] columns;
    private final String referencedTable;
    private final String referencedIndex;
    private final int[] referencedColumns;
    private final ReferentialAction onDelete;
    private final ReferentialAction onUpdate;

    ForeignKey(String name, String table, int[] columns, Index referenced, Statement.Reference reference) {
        this.name = name;
        this.table = table;
        this.columns = columns.clone();
        this.referencedTable = referenced.table();
        this.referencedIndex = referenced.name();
        this.referencedColumns = new int[referenced.width()];
        for (int i = 0; i < referencedColumns.length; i++) {
            referencedColumns[i] = referenced.column(i);
        }
        this.onDelete = reference.onDelete();
        this.onUpdate = reference.onUpdate();
    }

    /**
     * Returns the name of the constraint.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * Returns the name of the referencing table.
     *
     * @return the table that holds the foreign key
     */
    public String table() {
        return table;
    }

    /**
     * Returns the number of column pairs.
     *
     * @return the width of the key
     */
    public int width() {
        return columns.length;
    }

    /**
     * Returns a referencing column.
     *
     * @param position a position in the referenced index's key
     * @return the position, in the referencing table, of the column paired with that key column
     */
    public int column(int position) {
        return columns[position];
    }

    /**
     * Returns the name of the referenced table.
     *
     * @return the table whose key is referenced
     */
    public String referencedTable() {
        return referencedTable;
    }

    /**
     * Returns the name of the unique index that enforces the referenced key.
     *
     * @return the index name
     */
    public String referencedIndex() {
        return referencedIndex;
    }

    /**
     * Returns a referenced column.
     *
     * @param position a position in the referenced index's key
     * @return the position of that key column in the referenced table
     */
    public int referencedColumn(int position) {
        return referencedColumns[position];
    }

    /**
     * Returns what happens to the referencing rows when the referenced row is deleted.
     *
     * @return the action
     */
    public ReferentialAction onDelete() {
        return onDelete;
    }

    /**
     * Returns what happens to the referencing rows when the referenced key changes.
     *
     * @return the action
     */
    public ReferentialAction onUpdate() {
        return onUpdate;
    }
}
