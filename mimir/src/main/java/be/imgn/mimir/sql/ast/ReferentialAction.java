package be.imgn.mimir.sql.ast;

/** What a foreign key does to the referencing rows when the row they reference is deleted or its key changes. */
public enum ReferentialAction {
    /** The statement fails if referencing rows remain when it ends. */
    NO_ACTION("NO ACTION"),
    /** The statement fails at once if there are referencing rows. */
    RESTRICT("RESTRICT"),
    /** The referencing rows are deleted, or follow the new key. */
    CASCADE("CASCADE"),
    /** The referencing columns are set to null. */
    SET_NULL("SET NULL"),
    /** The referencing columns are set to their defaults. */
    SET_DEFAULT("SET DEFAULT");

    private final String sql;

    ReferentialAction(String sql) {
        this.sql = sql;
    }

    /**
     * Returns the action as written in SQL.
     *
     * @return the keywords of the action
     */
    public String sql() {
        return sql;
    }
}
