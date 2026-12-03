package be.imgn.mimir;

import java.time.Duration;

/** Settings for opening a database. Instances are immutable. */
public final class DatabaseOptions {

    private static final DatabaseOptions DEFAULTS = new DatabaseOptions(Durability.SYNC, Duration.ZERO, Duration.ZERO);

    private final Durability durability;
    private final Duration lockTimeout;
    private final Duration statementTimeout;

    private DatabaseOptions(Durability durability, Duration lockTimeout, Duration statementTimeout) {
        this.durability = durability;
        this.lockTimeout = lockTimeout;
        this.statementTimeout = statementTimeout;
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
        return new DatabaseOptions(value, lockTimeout, statementTimeout);
    }

    /**
     * Returns how safe a commit is when it returns.
     *
     * @return the durability
     */
    public Durability durability() {
        return durability;
    }

    /**
     * Returns options with another limit on how long a statement waits for a transaction that holds a row it needs, or
     * for the schema. Sessions start with it and can change it for themselves.
     *
     * @param value the limit, zero for none
     * @return the changed options
     * @throws IllegalArgumentException if the limit is negative
     */
    public DatabaseOptions lockTimeout(Duration value) {
        return new DatabaseOptions(durability, nonNegative(value), statementTimeout);
    }

    /**
     * Returns the limit on how long a statement waits for a lock.
     *
     * @return the limit, zero for none (the default)
     */
    public Duration lockTimeout() {
        return lockTimeout;
    }

    /**
     * Returns options with another limit on how long a statement runs, the reading of its result included. Sessions
     * start with it and can change it for themselves.
     *
     * @param value the limit, zero for none
     * @return the changed options
     * @throws IllegalArgumentException if the limit is negative
     */
    public DatabaseOptions statementTimeout(Duration value) {
        return new DatabaseOptions(durability, lockTimeout, nonNegative(value));
    }

    /**
     * Returns the limit on how long a statement runs.
     *
     * @return the limit, zero for none (the default)
     */
    public Duration statementTimeout() {
        return statementTimeout;
    }

    private static Duration nonNegative(Duration value) {
        if (value.isNegative()) {
            throw new IllegalArgumentException("a timeout cannot be negative");
        }
        return value;
    }
}
