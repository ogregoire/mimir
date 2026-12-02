package be.imgn.mimir.benchmarks;

import be.imgn.mimir.Database;
import be.imgn.mimir.Durability;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** The scenarios that measure throughput: reads, writes and transactions, on one and on several threads. */
final class Workloads {

    private static final String MAIN = "main";
    private static final String SUM = "SELECT sum(v) FROM t";
    private static final String COUNT = "SELECT count(*) FROM t";
    private static final List<Integer> THREADS = List.of(1, 4);
    private static final List<Integer> COMMITTERS = List.of(1, 4, 16);
    private static final int LOADS = 3;
    private static final int LARGE = 1_000_000;
    private static final double MEBIBYTE = 1 << 20;

    private Workloads() {}

    /** A fresh database holding the table with its rows. */
    static Database loaded(Harness harness, String name, Durability durability) {
        harness.delete(name);
        Database database = harness.open(name, durability);
        Harness.execute(database, Harness.TABLE);
        Harness.load(database, Harness.INSERT, Works.ROWS, Harness::row);
        return database;
    }

    private static String label(String what, int threads, Durability durability) {
        return what + " | " + durability + " | " + threads + (threads == 1 ? " thread" : " threads");
    }

    static void load(Harness harness, Report report) {
        for (int i = 1; i <= LOADS; i++) {
            harness.delete(MAIN);
            try (Database database = harness.open(MAIN, Durability.RELAXED)) {
                Harness.execute(database, Harness.TABLE);
                double rate = Harness.load(database, Harness.INSERT, Works.ROWS, Harness::row);
                report.value("load " + Works.ROWS + " rows in one transaction, run " + i, rate, "rows/s");
            }
        }
        harness.delete(MAIN);
    }

    static void lookup(Harness harness, Report report) {
        try (Database database = loaded(harness, MAIN, Durability.RELAXED)) {
            for (int threads : THREADS) {
                String label = label("point lookup by primary key", threads, Durability.RELAXED);
                report.rate(label, harness.measure(label, threads, Works.lookups(database)), "queries/s");
            }
        }
        harness.delete(MAIN);
    }

    static void range(Harness harness, Report report) {
        try (Database database = loaded(harness, MAIN, Durability.RELAXED)) {
            for (int threads : THREADS) {
                String label = label("range of " + Works.RANGE + " rows by primary key", threads, Durability.RELAXED);
                report.rate(label, harness.measure(label, threads, Works.ranges(database)), "queries/s");
            }
        }
        harness.delete(MAIN);
    }

    static void scan(Harness harness, Report report) {
        try (Database database = loaded(harness, MAIN, Durability.RELAXED)) {
            String count = label("full scan, count(*)", 1, Durability.RELAXED);
            report.rate(
                    count,
                    harness.measure(count, 1, Works.query(database, COUNT)).times(Works.ROWS),
                    "rows/s");
            String filter = label("full scan, filter and sum", 1, Durability.RELAXED);
            report.rate(
                    filter,
                    harness.measure(filter, 1, Works.query(database, "SELECT sum(v) FROM t WHERE v % 3 = 0"))
                            .times(Works.ROWS),
                    "rows/s");
        }
        harness.delete(MAIN);
    }

    static void update(Harness harness, Report report) {
        for (Durability durability : Durability.values()) {
            try (Database database = loaded(harness, MAIN, durability)) {
                for (int threads : durability == Durability.SYNC ? COMMITTERS : THREADS) {
                    String label = label("update one row by primary key", threads, durability);
                    long before = Harness.single(database, SUM);
                    Harness.Measured measured = harness.measure(label, threads, Works.updates(database));
                    Works.expect(before + measured.operations(), Harness.single(database, SUM));
                    report.rate(label, measured, "updates/s");
                }
            }
        }
        harness.delete(MAIN);
    }

    static void insert(Harness harness, Report report) {
        for (Durability durability : Durability.values()) {
            try (Database database = loaded(harness, MAIN, durability)) {
                AtomicInteger next = new AtomicInteger(Works.ROWS);
                for (int threads : durability == Durability.SYNC ? COMMITTERS : THREADS) {
                    String label = label("insert one row", threads, durability);
                    long before = Harness.single(database, COUNT);
                    Harness.Measured measured = harness.measure(label, threads, Works.inserts(database, next));
                    Works.expect(before + measured.operations(), Harness.single(database, COUNT));
                    report.rate(label, measured, "inserts/s");
                }
            }
        }
        harness.delete(MAIN);
    }

    static void transaction(Harness harness, Report report) {
        for (Durability durability : Durability.values()) {
            try (Database database = loaded(harness, MAIN, durability)) {
                long sum = Harness.single(database, SUM);
                for (int threads : durability == Durability.SYNC ? COMMITTERS : THREADS) {
                    String label = label("transaction: 2 reads, 2 updates", threads, durability);
                    report.rate(label, harness.measure(label, threads, Works.transfers(database)), "transactions/s");
                    Works.expect(sum, Harness.single(database, SUM));
                }
            }
        }
        harness.delete(MAIN);
    }

    /** Random reads and writes of a table several times larger than the buffer pool. */
    static void large(Harness harness, Report report) {
        harness.delete(MAIN);
        try (Database database = harness.open(MAIN, Durability.RELAXED)) {
            Harness.execute(database, Harness.TABLE);
            Harness.load(database, Harness.INSERT, LARGE, Harness::row);
            String rows = LARGE + " rows, ";
            for (int threads : THREADS) {
                String label = label(rows + "point lookup by primary key", threads, Durability.RELAXED);
                report.rate(label, harness.measure(label, threads, Works.lookups(database, LARGE)), "queries/s");
            }
            String label = label(rows + "update one row by primary key", 1, Durability.RELAXED);
            report.rate(label, harness.measure(label, 1, Works.updates(database, LARGE)), "updates/s");
        }
        report.value(LARGE + " rows: data file", harness.dataSize(MAIN) / MEBIBYTE, "MiB");
        harness.delete(MAIN);
    }

    static void jdbc(Harness harness, Report report) {
        try (Database database = loaded(harness, MAIN, Durability.RELAXED)) {
            String lookup = "point lookup by primary key, 1 thread, ";
            report.rate(lookup + "API", harness.measure(lookup + "API", 1, Works.lookups(database)), "queries/s");
            report.rate(lookup + "JDBC", harness.measure(lookup + "JDBC", 1, Works.jdbcLookups(database)), "queries/s");
            String update = "update one row, RELAXED, 1 thread, ";
            report.rate(update + "API", harness.measure(update + "API", 1, Works.updates(database)), "updates/s");
            report.rate(update + "JDBC", harness.measure(update + "JDBC", 1, Works.jdbcUpdates(database)), "updates/s");
        }
        harness.delete(MAIN);
    }
}
