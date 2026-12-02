package be.imgn.mimir.benchmarks;

import be.imgn.mimir.Database;
import be.imgn.mimir.DatabaseOptions;
import be.imgn.mimir.Durability;
import be.imgn.mimir.Mimir;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.PreparedQuery;
import be.imgn.mimir.Result;
import be.imgn.mimir.Session;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Runs work on several threads for a fixed time and counts what got done.
 *
 * <p>A measurement is a warm-up of half the time followed by two timed runs; the rate is their mean, and how far apart
 * they are is reported with it.
 */
final class Harness {

    /** The table most scenarios use. */
    static final String TABLE = "CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL, pad TEXT)";

    /** Inserts a row into {@link #TABLE}. */
    static final String INSERT = "INSERT INTO t VALUES (?, ?, ?)";

    /** The text every row carries, to give rows a realistic size. */
    static final String PAD = "x".repeat(100);

    /** The size of a log segment file, which the engine does not export. */
    private static final long LOG_SEGMENT = 16L << 20;

    private static final String LOG_DIRECTORY = "wal";
    private static final String LOG_SUFFIX = ".wal";
    private static final String DATA_FILE = "data.mimir";
    private static final double NANOS = 1e9;
    private static final double PERCENT = 100;

    private final Path root;
    private final long seconds;
    private final @Nullable Profiler profiler;

    Harness(Path root, long seconds, @Nullable Profiler profiler) {
        this.root = root;
        this.seconds = seconds;
        this.profiler = profiler;
    }

    /** How long a timed run lasts. */
    long seconds() {
        return seconds;
    }

    /** The directory of a database, which need not exist yet. */
    Path directory(String name) {
        return root.resolve(name);
    }

    /** Opens a database under the benchmark directory, creating it if needed. */
    Database open(String name, Durability durability) {
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Mimir.open(directory(name), DatabaseOptions.defaults().durability(durability));
    }

    /** Deletes a database. */
    void delete(String name) {
        Path directory = directory(name);
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Runs a statement that returns nothing of interest. */
    static void execute(Database database, String sql) {
        try (Session session = database.connect()) {
            session.execute(sql).close();
        }
    }

    /** The parameters of {@link #INSERT} for a key: the value is the key. */
    static Object[] row(int key) {
        return new Object[] {key, key, PAD};
    }

    /**
     * Fills a table in one transaction.
     *
     * @return rows per second
     */
    static double load(Database database, String insert, int rows, IntFunction<Object[]> parameters) {
        try (Session session = database.connect()) {
            long start = System.nanoTime();
            session.execute("BEGIN").close();
            try (PreparedQuery row = session.prepare(insert)) {
                for (int i = 0; i < rows; i++) {
                    row.execute(parameters.apply(i)).close();
                }
            }
            session.execute("COMMIT").close();
            return rows * NANOS / (System.nanoTime() - start);
        }
    }

    /** Reads a result to its end and returns how many rows it had. */
    static long drain(Result result) {
        long rows = 0;
        try (result) {
            while (result.next()) {
                rows++;
            }
        }
        return rows;
    }

    /** The only value of a one-row, one-column query, as a number. */
    static long single(Database database, String sql) {
        try (Session session = database.connect();
                Result result = session.execute(sql)) {
            if (!result.next() || !(result.get(0) instanceof Number number)) {
                throw new IllegalStateException("no number from " + sql);
            }
            return number.longValue();
        }
    }

    /**
     * The position of the end of a database's log: what has been written to it since the database was created. It is
     * exact only while the database is closed.
     */
    long logEnd(String name) {
        Path directory = directory(name).resolve(LOG_DIRECTORY);
        long last = -1;
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.toList()) {
                String segment = file.getFileName().toString();
                if (segment.endsWith(LOG_SUFFIX)) {
                    last = Math.max(last, Long.parseLong(segment.substring(0, segment.length() - LOG_SUFFIX.length())));
                }
            }
            if (last < 0) {
                throw new IllegalStateException("no log in " + directory);
            }
            String tail = String.format(Locale.ROOT, "%012d%s", last, LOG_SUFFIX);
            return last * LOG_SEGMENT + Files.size(directory.resolve(tail));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The size of a database's data file. */
    long dataSize(String name) {
        try {
            return Files.size(directory(name).resolve(DATA_FILE));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Measures work on some threads; the name is that of the profile, if profiles are recorded. */
    Measured measure(String name, int threads, Work work) {
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            long[] warmUp = run(pool, threads, Math.max(1, seconds / 2), work);
            if (profiler != null) {
                profiler.start();
            }
            long[] first = run(pool, threads, seconds, work);
            long[] second = run(pool, threads, seconds, work);
            if (profiler != null) {
                profiler.stop(name);
            }
            double rate = (first[0] + second[0]) / (2.0 * seconds);
            double spread = rate == 0 ? 0 : PERCENT * Math.abs(first[0] - second[0]) / (seconds * rate);
            return new Measured(rate, spread, warmUp[0] + first[0] + second[0], warmUp[1] + first[1] + second[1]);
        }
    }

    /** Runs the work on every thread until the time is over; returns the operations done and those that failed. */
    private static long[] run(ExecutorService pool, int threads, long seconds, Work work) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        List<Future<Loop>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                Loop loop = new Loop(deadline);
                work.run(loop);
                return loop;
            }));
        }
        long[] totals = new long[2];
        for (Future<Loop> future : futures) {
            try {
                Loop loop = future.get();
                totals[0] += loop.done;
                totals[1] += loop.failed;
            } catch (ExecutionException e) {
                throw new IllegalStateException(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        return totals;
    }

    /** What a thread does: it opens what it needs, then hands one operation to the loop. */
    @FunctionalInterface
    interface Work {
        void run(Loop loop) throws SQLException;
    }

    /** One operation. */
    @FunctionalInterface
    interface Step {
        void run(ThreadLocalRandom random) throws SQLException;
    }

    /** Repeats an operation until the time is over. An operation that throws is counted as failed. */
    static final class Loop {
        private final long deadline;
        private long done;
        private long failed;

        private Loop(long deadline) {
            this.deadline = deadline;
        }

        void repeat(Step step) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            while (System.nanoTime() < deadline) {
                try {
                    step.run(random);
                    done++;
                } catch (MimirException | SQLException e) {
                    failed++;
                }
            }
        }
    }

    /**
     * The outcome of a measurement.
     *
     * @param rate operations per second, the mean of the two timed runs
     * @param spread the difference between the two timed runs, in percent of the rate
     * @param operations the operations that succeeded, warm-up included
     * @param failures the operations that failed, warm-up included
     */
    record Measured(double rate, double spread, long operations, long failures) {

        /** The same measurement counted in another unit, of which every operation handles several. */
        Measured times(long factor) {
            return new Measured(rate * factor, spread, operations, failures);
        }
    }
}
