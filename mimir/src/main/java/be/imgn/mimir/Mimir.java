package be.imgn.mimir;

import be.imgn.mimir.engine.Engine;
import java.nio.file.Path;

/** Entry point: opens databases. */
public final class Mimir {

    private Mimir() {}

    /**
     * Opens the database stored in a directory, creating it if the directory is empty or absent.
     *
     * @param directory the directory holding the database files
     * @return the open database, to be closed by the caller
     * @throws MimirException if the directory cannot be used or does not hold a valid database
     */
    public static Database open(Path directory) {
        return Engine.open(directory, DatabaseOptions.defaults());
    }

    /**
     * Opens the database stored in a directory with the given settings, creating it if the directory is empty or
     * absent.
     *
     * @param directory the directory holding the database files
     * @param options the settings
     * @return the open database, to be closed by the caller
     * @throws MimirException if the directory cannot be used or does not hold a valid database
     */
    public static Database open(Path directory, DatabaseOptions options) {
        return Engine.open(directory, options);
    }
}
