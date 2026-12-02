package be.imgn.mimir.jdbc;

import be.imgn.mimir.Database;
import be.imgn.mimir.DatabaseOptions;
import be.imgn.mimir.Durability;
import be.imgn.mimir.Mimir;
import be.imgn.mimir.MimirException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The databases this JVM has open through the driver.
 *
 * <p>A directory can be opened by one database at a time, so the connections to a directory share one: it is opened for
 * the first connection and closed with the last. Opening and closing happen inside the map's own lock for the
 * directory, so a connection being made never meets a database that is just closing.
 */
final class Databases {

    private static final String UNABLE_TO_CONNECT = "08001";
    private static final Map<Path, Shared> OPEN = new ConcurrentHashMap<>();

    private Databases() {}

    /** Returns the database of a directory, opening it if no connection uses it yet, and counts one more user. */
    static Shared acquire(Path directory, Durability durability) throws SQLException {
        Path key;
        try {
            Files.createDirectories(directory);
            key = directory.toRealPath();
        } catch (IOException e) {
            throw new SQLNonTransientConnectionException(
                    "cannot use database directory " + directory + ": " + e.getMessage(), UNABLE_TO_CONNECT, e);
        }
        Shared shared;
        try {
            shared = OPEN.compute(key, (path, open) -> {
                Shared target = open != null ? open : new Shared(path, durability);
                target.users++;
                return target;
            });
        } catch (MimirException e) {
            throw new SQLNonTransientConnectionException(e.getMessage(), e.sqlState(), e);
        }
        if (shared.durability != durability) {
            release(shared);
            throw new SQLNonTransientConnectionException(
                    "database " + key + " is already open with durability " + shared.durability, UNABLE_TO_CONNECT);
        }
        return shared;
    }

    /** Counts one user less and closes the database when none is left. */
    static void release(Shared shared) {
        OPEN.compute(shared.directory, (path, open) -> {
            if (open != shared) {
                return open;
            }
            shared.users--;
            if (shared.users > 0) {
                return shared;
            }
            shared.database.close();
            return null;
        });
    }

    /** An open database and the number of connections using it. */
    static final class Shared {
        private final Path directory;
        private final Durability durability;
        private final Database database;
        private int users;

        Shared(Path directory, Durability durability) {
            this.directory = directory;
            this.durability = durability;
            this.database = Mimir.open(directory, DatabaseOptions.defaults().durability(durability));
        }

        Database database() {
            return database;
        }
    }
}
