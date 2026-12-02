package be.imgn.mimir.catalog;

import be.imgn.mimir.storage.BTree;

/** An index on a table. */
public final class Index {

    private final String name;
    private final String table;
    private final int[] columns;
    private final boolean[] descending;
    private final boolean unique;
    private final BTree tree;
    private volatile long catalogTid;

    Index(String name, String table, int[] columns, boolean[] descending, boolean unique, BTree tree, long catalogTid) {
        this.name = name;
        this.table = table;
        this.columns = columns.clone();
        this.descending = descending.clone();
        this.unique = unique;
        this.tree = tree;
        this.catalogTid = catalogTid;
    }

    /**
     * Returns the index name.
     *
     * @return the name
     */
    public String name() {
        return name;
    }

    /**
     * Returns the name of the indexed table.
     *
     * @return the table name
     */
    public String table() {
        return table;
    }

    /**
     * Returns the number of indexed columns.
     *
     * @return the key width
     */
    public int width() {
        return columns.length;
    }

    /**
     * Returns the table position of an indexed column.
     *
     * @param keyPosition the position of the column in the key
     * @return the position of the column in the table
     */
    public int column(int keyPosition) {
        return columns[keyPosition];
    }

    /**
     * Tells whether an indexed column is ordered descending.
     *
     * @param keyPosition the position of the column in the key
     * @return whether it is descending
     */
    public boolean descending(int keyPosition) {
        return descending[keyPosition];
    }

    /**
     * Tells whether the index enforces uniqueness.
     *
     * @return whether two visible rows may not share a key
     */
    public boolean unique() {
        return unique;
    }

    /**
     * Returns the B+tree holding the entries.
     *
     * @return the tree
     */
    public BTree tree() {
        return tree;
    }

    long catalogTid() {
        return catalogTid;
    }

    /** Records where the catalog row of the object lives after it was stored again. */
    void catalogTid(long tid) {
        catalogTid = tid;
    }
}
