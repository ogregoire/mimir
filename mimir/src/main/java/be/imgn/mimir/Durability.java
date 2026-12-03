package be.imgn.mimir;

/** How safe a commit is when it returns. The database stays consistent after a crash whichever is chosen. */
public enum Durability {
    /**
     * A commit returns after it has been forced to stable storage. Commits of concurrent sessions share the forcing.
     */
    SYNC,
    /**
     * A commit returns after it has been handed to the operating system. It survives a crash of the process; a crash of
     * the machine may lose the most recent commits.
     */
    RELAXED,

    /**
     * A commit returns at once; a background thread hands the commits to the operating system and forces them to stable
     * storage about every 100 milliseconds. A crash of the process or of the machine may lose the most recent commits,
     * never an earlier one while keeping a later one. Closing the database writes everything.
     */
    ASYNC
}
