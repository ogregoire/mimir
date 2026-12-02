package be.imgn.mimir.benchmarks;

import be.imgn.mimir.Database;
import be.imgn.mimir.Durability;
import be.imgn.mimir.PreparedQuery;
import be.imgn.mimir.Session;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/** The scenarios that put a number on a structural choice of the engine: what it writes, and what versions cost. */
final class Structure {

    private static final String NAME = "structure";
    private static final List<Integer> SECONDARY_INDEXES = List.of(0, 1, 3);
    private static final List<Integer> DEAD_VERSIONS = List.of(0, 100, 900);
    private static final List<Integer> BATCHES = List.of(2_000, 20_000, 200_000);
    private static final int SMALL_TABLE = 1000;
    private static final int VERSIONED_ROW = 7;
    private static final int FORCED_BYTES = 100;
    private static final long SEED = 42;
    private static final String WIDE_TABLE =
            "CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL, pad TEXT, a INT, b INT, c INT)";
    private static final String WIDE_INSERT = "INSERT INTO t (id, v, pad, a, b, c) VALUES (?, ?, ?, 1, 2, 3)";
    private static final String NARROW_INSERT = "INSERT INTO t (id, v) VALUES (?, ?)";

    private Structure() {}

    /** What the disk gives: small writes each followed by a force, as a commit does. */
    static void fsync(Harness harness, Report report) {
        Path file = harness.directory("fsync.bin");
        try {
            Files.createDirectories(harness.directory(""));
            long forces = 0;
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(harness.seconds());
                while (System.nanoTime() < deadline) {
                    channel.write(ByteBuffer.wrap(new byte[FORCED_BYTES]));
                    channel.force(false);
                    forces++;
                }
            }
            Files.delete(file);
            report.value(
                    "raw " + FORCED_BYTES + "-byte write + force, 1 thread",
                    forces / (double) harness.seconds(),
                    "forces/s");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** What each secondary index costs an update that changes none of its columns. */
    static void indexes(Harness harness, Report report) {
        int batch = BATCHES.getLast();
        for (int indexes : SECONDARY_INDEXES) {
            harness.delete(NAME);
            String label = "update one row, " + indexes + " secondary indexes";
            try (Database database = harness.open(NAME, Durability.RELAXED)) {
                Harness.execute(database, WIDE_TABLE);
                Harness.load(database, WIDE_INSERT, Works.ROWS, Harness::row);
                for (int i = 0; i < indexes; i++) {
                    Harness.execute(database, "CREATE INDEX t_" + i + " ON t (" + "abc".charAt(i) + ", id)");
                }
                report.rate(label, harness.measure(label, 1, Works.updates(database)), "updates/s");
            }
            long before = harness.logEnd(NAME);
            try (Database database = harness.open(NAME, Durability.RELAXED)) {
                updates(database, batch);
            }
            report.value(
                    "  log per update, over " + batch + " updates",
                    (harness.logEnd(NAME) - before) / (double) batch,
                    "bytes");
        }
        harness.delete(NAME);
    }

    /** What reading a row costs while old versions of it wait for vacuum. */
    static void versions(Harness harness, Report report) {
        harness.delete(NAME);
        try (Database database = harness.open(NAME, Durability.RELAXED)) {
            Harness.execute(database, Harness.TABLE);
            Harness.load(database, Harness.INSERT, SMALL_TABLE, Harness::row);
            for (int versions : DEAD_VERSIONS) {
                Harness.execute(database, "VACUUM");
                try (Session session = database.connect();
                        PreparedQuery update = session.prepare(Works.UPDATE)) {
                    for (int i = 0; i < versions; i++) {
                        update.execute(VERSIONED_ROW).close();
                    }
                }
                String label = "lookup of a row with " + versions + " dead versions";
                Harness.Work work = Works.query(database, "SELECT v FROM t WHERE id = " + VERSIONED_ROW);
                report.rate(label, harness.measure(label, 1, work), "queries/s");
            }
        }
        harness.delete(NAME);
    }

    /** Bytes in the data file and in the log for every row loaded. */
    static void space(Harness harness, Report report) {
        space(harness, report, "row of 2 integers, no index", "CREATE TABLE t (id INT, v INT)", NARROW_INSERT);
        space(
                harness,
                report,
                "row of 2 integers, primary key",
                "CREATE TABLE t (id INT PRIMARY KEY, v INT)",
                NARROW_INSERT);
        space(harness, report, "row of 2 integers and 100 characters, primary key", Harness.TABLE, Harness.INSERT);
    }

    private static void space(Harness harness, Report report, String label, String table, String insert) {
        harness.delete(NAME);
        try (Database database = harness.open(NAME, Durability.RELAXED)) {
            Harness.execute(database, table);
        }
        long data = harness.dataSize(NAME);
        long log = harness.logEnd(NAME);
        try (Database database = harness.open(NAME, Durability.RELAXED)) {
            Harness.load(
                    database,
                    insert,
                    Works.ROWS,
                    insert.equals(NARROW_INSERT) ? key -> new Object[] {key, key} : Harness::row);
        }
        report.value(label + ": data file", (harness.dataSize(NAME) - data) / (double) Works.ROWS, "bytes/row");
        report.value(label + ": log of the load", (harness.logEnd(NAME) - log) / (double) Works.ROWS, "bytes/row");
        harness.delete(NAME);
    }

    /**
     * Log bytes per single-row transaction, for batches of growing size that each start right after a checkpoint: the
     * first change of a page after a checkpoint logs the whole page.
     */
    static void log(Harness harness, Report report) {
        Workloads.loaded(harness, NAME, Durability.RELAXED).close();
        for (int batch : BATCHES) {
            long before = harness.logEnd(NAME);
            try (Database database = harness.open(NAME, Durability.RELAXED)) {
                updates(database, batch);
            }
            report.value(
                    "log per update, " + batch + " updates after a checkpoint",
                    (harness.logEnd(NAME) - before) / (double) batch,
                    "bytes");
        }
        int next = Works.ROWS;
        for (int batch : BATCHES) {
            long before = harness.logEnd(NAME);
            try (Database database = harness.open(NAME, Durability.RELAXED);
                    Session session = database.connect();
                    PreparedQuery insert = session.prepare(Harness.INSERT)) {
                for (int i = 0; i < batch; i++) {
                    insert.execute(Harness.row(next++)).close();
                }
            }
            report.value(
                    "log per insert, " + batch + " inserts after a checkpoint",
                    (harness.logEnd(NAME) - before) / (double) batch,
                    "bytes");
        }
        harness.delete(NAME);
    }

    private static void updates(Database database, int count) {
        Random random = new Random(SEED);
        try (Session session = database.connect();
                PreparedQuery update = session.prepare(Works.UPDATE)) {
            for (int i = 0; i < count; i++) {
                update.execute(random.nextInt(Works.ROWS)).close();
            }
        }
    }
}
