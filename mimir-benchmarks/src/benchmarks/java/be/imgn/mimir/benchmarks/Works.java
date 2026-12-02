package be.imgn.mimir.benchmarks;

import be.imgn.mimir.Database;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.PreparedQuery;
import be.imgn.mimir.Session;
import be.imgn.mimir.jdbc.MimirDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.atomic.AtomicInteger;

/** The operations that are measured. Each checks what it read, so that a failure cannot pass for speed. */
final class Works {

    /** The rows of the table most scenarios use. */
    static final int ROWS = 100_000;

    /** The rows a range query reads. */
    static final int RANGE = 100;

    /** Reads one row by its primary key. */
    static final String LOOKUP = "SELECT v FROM t WHERE id = ?";

    /** Changes one row found by its primary key. */
    static final String UPDATE = "UPDATE t SET v = v + 1 WHERE id = ?";

    private Works() {}

    /** Fails the benchmark when a query did not return what it must. */
    static void expect(long expected, long actual) {
        if (expected != actual) {
            throw new IllegalStateException("expected " + expected + " but got " + actual);
        }
    }

    /** Reads random rows by primary key. */
    static Harness.Work lookups(Database database) {
        return lookups(database, ROWS);
    }

    /** Reads by primary key random rows among the first ones. */
    static Harness.Work lookups(Database database, int among) {
        return loop -> {
            try (Session session = database.connect();
                    PreparedQuery query = session.prepare(LOOKUP)) {
                loop.repeat(random -> expect(1, Harness.drain(query.execute(random.nextInt(among)))));
            }
        };
    }

    /** Reads {@link #RANGE} consecutive rows by primary key. */
    static Harness.Work ranges(Database database) {
        return loop -> {
            try (Session session = database.connect();
                    PreparedQuery query = session.prepare("SELECT id, v FROM t WHERE id BETWEEN ? AND ?")) {
                loop.repeat(random -> {
                    int from = random.nextInt(ROWS - RANGE);
                    expect(RANGE, Harness.drain(query.execute(from, from + RANGE - 1)));
                });
            }
        };
    }

    /** Runs a query without parameters that returns one row. */
    static Harness.Work query(Database database, String sql) {
        return loop -> {
            try (Session session = database.connect();
                    PreparedQuery query = session.prepare(sql)) {
                loop.repeat(random -> expect(1, Harness.drain(query.execute())));
            }
        };
    }

    /** Adds one to a random row, each in its own transaction. */
    static Harness.Work updates(Database database) {
        return updates(database, ROWS);
    }

    /** Adds one to a random row among the first ones, each in its own transaction. */
    static Harness.Work updates(Database database, int among) {
        return loop -> {
            try (Session session = database.connect();
                    PreparedQuery update = session.prepare(UPDATE)) {
                loop.repeat(random ->
                        expect(1, update.execute(random.nextInt(among)).updateCount()));
            }
        };
    }

    /** Inserts rows with keys taken from a counter, each in its own transaction. */
    static Harness.Work inserts(Database database, AtomicInteger next) {
        return loop -> {
            try (Session session = database.connect();
                    PreparedQuery insert = session.prepare(Harness.INSERT)) {
                loop.repeat(random -> expect(
                        1, insert.execute(Harness.row(next.getAndIncrement())).updateCount()));
            }
        };
    }

    /** Moves one from a row to another in a transaction that first reads both; the sum of the table stays. */
    static Harness.Work transfers(Database database) {
        return loop -> {
            try (Session session = database.connect();
                    PreparedQuery read = session.prepare(LOOKUP);
                    PreparedQuery write = session.prepare("UPDATE t SET v = v + ? WHERE id = ?")) {
                loop.repeat(random -> {
                    int from = random.nextInt(ROWS);
                    int to = (from + 1 + random.nextInt(ROWS - 1)) % ROWS;
                    transfer(session, read, write, Math.min(from, to), Math.max(from, to));
                });
            }
        };
    }

    private static void transfer(Session session, PreparedQuery read, PreparedQuery write, int low, int high) {
        session.execute("BEGIN").close();
        try {
            expect(1, Harness.drain(read.execute(low)));
            expect(1, Harness.drain(read.execute(high)));
            expect(1, write.execute(-1, low).updateCount());
            expect(1, write.execute(1, high).updateCount());
            session.execute("COMMIT").close();
        } catch (MimirException e) {
            session.execute("ROLLBACK").close();
            throw e;
        }
    }

    /** Reads random rows by primary key through the JDBC driver. */
    static Harness.Work jdbcLookups(Database database) {
        return loop -> {
            try (Connection connection = new MimirDataSource(database).getConnection();
                    PreparedStatement query = connection.prepareStatement(LOOKUP)) {
                loop.repeat(random -> {
                    query.setInt(1, random.nextInt(ROWS));
                    try (ResultSet rows = query.executeQuery()) {
                        expect(1, rows.next() ? 1 : 0);
                        rows.getInt(1);
                    }
                });
            }
        };
    }

    /** Adds one to a random row through the JDBC driver, in autocommit mode. */
    static Harness.Work jdbcUpdates(Database database) {
        return loop -> {
            try (Connection connection = new MimirDataSource(database).getConnection();
                    PreparedStatement update = connection.prepareStatement(UPDATE)) {
                loop.repeat(random -> {
                    update.setInt(1, random.nextInt(ROWS));
                    expect(1, update.executeUpdate());
                });
            }
        };
    }
}
