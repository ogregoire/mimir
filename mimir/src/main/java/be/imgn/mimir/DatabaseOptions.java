package be.imgn.mimir;

/** Settings for opening a database. Instances are immutable. */
public final class DatabaseOptions {

    private static final DatabaseOptions DEFAULTS = new DatabaseOptions(Durability.SYNC);

    private final Durability durability;

    private DatabaseOptions(Durability durability) {
        this.durability = durability;
    }

    /**
     * Returns the default settings: {@link Durability#SYNC}.
     *
     * @return the defaults
     */
    public static DatabaseOptions defaults() {
        return DEFAULTS;
    }

    /**
     * Returns these settings with another durability.
     *
     * @param value how safe a commit must be when it returns
     * @return the changed settings
     */
    public DatabaseOptions durability(Durability value) {
        return new DatabaseOptions(value);
    }

    /**
     * Returns how safe a commit is when it returns.
     *
     * @return the durability
     */
    public Durability durability() {
        return durability;
    }
}
