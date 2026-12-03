package be.imgn.mimir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConcurrencyTest {

    private static final int THREADS = 8;
    private static final Duration LONG = Duration.ofSeconds(30);
    private static final int KEYS = 12;
    private static final String ORPHANS = "SELECT count(*) FROM child c WHERE c.parent IS NOT NULL"
            + " AND NOT EXISTS (SELECT 1 FROM parent p WHERE p.id = c.parent)";
    private static final DatabaseOptions RELAXED = DatabaseOptions.defaults().durability(Durability.RELAXED);

    @TempDir
    Path dir;

    private static long scalar(Session session, String sql, Object... parameters) {
        try (Result result = session.execute(sql, parameters)) {
            assertThat(result.next()).isTrue();
            return (Long) Objects.requireNonNull(result.get(0));
        }
    }

    private static long count(Session session, String sql, Object... parameters) {
        try (Result result = session.execute(sql, parameters)) {
            return result.updateCount();
        }
    }

    /** Runs a task on every thread, each with its own session, and returns what the tasks returned. */
    private static <T> List<T> onAllThreads(Database database, Worker<T> worker) throws Exception {
        List<T> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                int thread = i;
                Callable<T> task = () -> {
                    try (Session session = database.connect()) {
                        return worker.work(session, thread);
                    }
                };
                futures.add(pool.submit(task));
            }
            for (Future<T> future : futures) {
                results.add(future.get(120, TimeUnit.SECONDS));
            }
        }
        return results;
    }

    @Test
    void concurrentIncrementsAreNotLost() throws Exception {
        int rounds = 200;
        try (Database database = Mimir.open(dir, RELAXED);
                Session session = database.connect()) {
            session.execute("CREATE TABLE counter (id INT PRIMARY KEY, n INT)").close();
            session.execute("INSERT INTO counter VALUES (1, 0), (2, 0)").close();
            onAllThreads(database, (own, thread) -> {
                for (int i = 0; i < rounds; i++) {
                    assertThat(count(own, "UPDATE counter SET n = n + 1 WHERE id = 1"))
                            .isEqualTo(1);
                    assertThat(count(own, "UPDATE counter SET n = n + 1 WHERE n >= 0 AND id = 2"))
                            .isEqualTo(1);
                }
                return thread;
            });
            assertThat(scalar(session, "SELECT n FROM counter WHERE id = 1")).isEqualTo((long) THREADS * rounds);
            assertThat(scalar(session, "SELECT sum(n) FROM counter")).isEqualTo(2L * THREADS * rounds);
            assertThat(scalar(session, "SELECT count(*) FROM counter")).isEqualTo(2);
        }
    }

    @Test
    void aUniqueKeyIsGivenToOneWriterOnly() throws Exception {
        int keys = 300;
        try (Database database = Mimir.open(dir, RELAXED);
                Session session = database.connect()) {
            session.execute("CREATE TABLE claim (k INT PRIMARY KEY, owner INT, tag TEXT UNIQUE)")
                    .close();
            List<Integer> won = onAllThreads(database, (own, thread) -> {
                int inserted = 0;
                for (int k = 0; k < keys; k++) {
                    try {
                        inserted += (int) count(own, "INSERT INTO claim VALUES (?, ?, ?)", k, thread, "t" + k);
                    } catch (MimirException e) {
                        assertThat(e.sqlState()).isEqualTo("23505");
                    }
                    inserted += (int) count(
                            own, "INSERT INTO claim VALUES (?, ?, NULL) ON CONFLICT (k) DO NOTHING", k + keys, thread);
                }
                return inserted;
            });
            assertThat(won.stream().mapToInt(Integer::intValue).sum()).isEqualTo(2 * keys);
            assertThat(scalar(session, "SELECT count(*) FROM claim")).isEqualTo(2L * keys);
            assertThat(scalar(session, "SELECT count(DISTINCT k) FROM claim")).isEqualTo(2L * keys);
            assertThat(scalar(session, "SELECT count(DISTINCT tag) FROM claim")).isEqualTo(keys);
            for (int thread = 0; thread < THREADS; thread++) {
                assertThat(scalar(session, "SELECT count(*) FROM claim WHERE owner = ?", thread))
                        .isEqualTo((long) won.get(thread));
            }
        }
    }

    @Test
    void readersSeeConsistentSnapshotsWhileWritersWork() throws Exception {
        int accounts = 20;
        long total = accounts * 100L;
        AtomicBoolean done = new AtomicBoolean();
        AtomicInteger transfers = new AtomicInteger();
        try (Database database = Mimir.open(dir, RELAXED);
                Session session = database.connect()) {
            session.execute("CREATE TABLE acct (id INT PRIMARY KEY, balance INT NOT NULL)")
                    .close();
            for (int i = 0; i < accounts; i++) {
                session.execute("INSERT INTO acct VALUES (?, 100)", i).close();
            }
            List<Long> checks = onAllThreads(database, (own, thread) -> {
                long seen = 0;
                if (thread % 2 == 0) {
                    for (int i = 0; i < 300; i++) {
                        int from = ThreadLocalRandom.current().nextInt(accounts);
                        int to = (from + 1 + ThreadLocalRandom.current().nextInt(accounts - 1)) % accounts;
                        assertThat(count(
                                        own,
                                        "UPDATE acct SET balance = balance + CASE WHEN id = $1 THEN -1 ELSE 1 END"
                                                + " WHERE id IN ($1, $2)",
                                        from,
                                        to))
                                .isEqualTo(2);
                        transfers.incrementAndGet();
                    }
                    done.set(true);
                } else {
                    while (!done.get()) {
                        assertThat(scalar(own, "SELECT sum(balance) FROM acct")).isEqualTo(total);
                        assertThat(scalar(own, "SELECT count(*) FROM acct WHERE id >= 0"))
                                .isEqualTo(accounts);
                        seen++;
                    }
                }
                return seen;
            });
            assertThat(checks.stream().mapToLong(Long::longValue).sum()).isPositive();
            assertThat(transfers.get()).isEqualTo(THREADS / 2 * 300);
            assertThat(scalar(session, "SELECT sum(balance) FROM acct")).isEqualTo(total);
        }
    }

    @Test
    void definitionsRunAloneBetweenStatements() throws Exception {
        try (Database database = Mimir.open(dir, RELAXED);
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id INT, v INT)").close();
            onAllThreads(database, (own, thread) -> {
                for (int i = 0; i < 50; i++) {
                    own.execute("INSERT INTO t VALUES (?, ?)", thread * 1000 + i, i)
                            .close();
                    if (thread == 0 && i % 10 == 0) {
                        own.execute("CREATE INDEX IF NOT EXISTS t_id ON t (id)").close();
                        own.execute("CREATE TABLE IF NOT EXISTS other (x INT)").close();
                    }
                    if (thread == 1 && i % 10 == 5) {
                        own.execute("DROP INDEX IF EXISTS t_id").close();
                    }
                    assertThat(scalar(own, "SELECT count(*) FROM t WHERE id = ?", thread * 1000 + i))
                            .isEqualTo(1);
                }
                return thread;
            });
            session.execute("CREATE UNIQUE INDEX t_unique ON t (id)").close();
            assertThat(scalar(session, "SELECT count(*) FROM t")).isEqualTo(THREADS * 50L);
        }
    }

    @Test
    void statementsSeeATableBeforeOrAfterAnAlteration() throws Exception {
        List<String> alterations = List.of(
                "ALTER TABLE t ADD COLUMN w INT DEFAULT 5",
                "ALTER TABLE t ALTER COLUMN v TYPE BIGINT, RENAME COLUMN extra TO note",
                "ALTER TABLE t DROP COLUMN w",
                "ALTER TABLE t ALTER COLUMN v TYPE INT, RENAME COLUMN note TO extra",
                "ALTER TABLE t ADD CONSTRAINT positive CHECK (v > 0)",
                "ALTER TABLE t DROP CONSTRAINT positive");
        int rounds = 60;
        try (Database database = Mimir.open(dir, RELAXED);
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL, extra TEXT DEFAULT 'x')")
                    .close();
            session.execute("CREATE INDEX t_v ON t (v)").close();
            List<Integer> altered = onAllThreads(database, (own, thread) -> {
                if (thread == 0) {
                    for (int i = 0; i < rounds; i++) {
                        own.execute(alterations.get(i % alterations.size())).close();
                    }
                    return rounds;
                }
                writeThroughAlterations(own, thread, rounds);
                return 0;
            });
            assertThat(altered).contains(rounds);
            long rows = (THREADS - 1L) * rounds;
            assertThat(scalar(session, "SELECT count(*) FROM t")).isEqualTo(rows);
            assertThat(scalar(session, "SELECT count(*) FROM t WHERE v = 2 AND extra = 'x'"))
                    .isEqualTo(rows);
            assertThat(outcome(session, "INSERT INTO t (id, v) VALUES (1000, 1)"))
                    .isEqualTo("23505");
        }
    }

    /** Inserts, updates and reads rows of its own with statements prepared once, while the table is altered. */
    private static void writeThroughAlterations(Session own, int thread, int rounds) {
        try (PreparedQuery insert = own.prepare("INSERT INTO t (id, v) VALUES (?, 1)");
                PreparedQuery update = own.prepare("UPDATE t SET v = v + 1 WHERE id = ?");
                PreparedQuery mine = own.prepare("SELECT count(*), sum(v) FROM t WHERE id BETWEEN ? AND ?");
                PreparedQuery whole = own.prepare("SELECT * FROM t WHERE id = ?")) {
            for (int i = 0; i < rounds; i++) {
                int id = thread * 1000 + i;
                insert.execute(id).close();
                update.execute(id).close();
                assertThat(row(mine.execute(thread * 1000, id))).containsExactly(i + 1L, 2L * (i + 1));
                List<Object> all = row(whole.execute(id));
                assertThat(all.size()).isBetween(3, 4);
                assertThat(all.subList(0, 3)).containsExactly((long) id, 2L, "x");
            }
        }
    }

    private static List<Object> row(Result result) {
        try (result) {
            assertThat(result.next()).isTrue();
            List<Object> values = new ArrayList<>();
            for (int i = 0; i < result.columnCount(); i++) {
                Object value = Objects.requireNonNull(result.get(i));
                values.add(value instanceof Number number ? (Object) number.longValue() : value);
            }
            return values;
        }
    }

    @Test
    void repeatableReadTransfersKeepTheTotalWhenRetried() throws Exception {
        int accounts = 6;
        try (Database database = Mimir.open(dir, RELAXED);
                Session session = database.connect()) {
            session.execute("CREATE TABLE acct (id INT PRIMARY KEY, balance INT NOT NULL)")
                    .close();
            for (int i = 0; i < accounts; i++) {
                session.execute("INSERT INTO acct VALUES (?, 100)", i).close();
            }
            List<Integer> retries = onAllThreads(database, (own, thread) -> {
                int failures = 0;
                for (int i = 0; i < 60; i++) {
                    int from = ThreadLocalRandom.current().nextInt(accounts);
                    int to = (from + 1 + ThreadLocalRandom.current().nextInt(accounts - 1)) % accounts;
                    while (!transfer(own, from, to)) {
                        failures++;
                    }
                }
                return failures;
            });
            assertThat(retries).allMatch(count -> count >= 0);
            assertThat(scalar(session, "SELECT sum(balance) FROM acct")).isEqualTo(accounts * 100L);
            assertThat(scalar(session, "SELECT count(*) FROM acct")).isEqualTo(accounts);
        }
    }

    /** Moves one unit between two accounts in a REPEATABLE READ transaction; false if it had to be rolled back. */
    private static boolean transfer(Session session, int from, int to) {
        session.execute("BEGIN ISOLATION LEVEL REPEATABLE READ").close();
        try {
            long balance = scalar(session, "SELECT balance FROM acct WHERE id = ?", from);
            count(session, "UPDATE acct SET balance = ? WHERE id = ?", balance - 1, from);
            long other = scalar(session, "SELECT balance FROM acct WHERE id = ?", to);
            count(session, "UPDATE acct SET balance = ? WHERE id = ?", other + 1, to);
            session.execute("COMMIT").close();
            return true;
        } catch (MimirException e) {
            assertThat(e.sqlState()).isIn("40001", "40P01");
            session.execute("ROLLBACK").close();
            return false;
        }
    }

    @Test
    void aDeadlockIsBrokenByFailingOneTransaction() throws Exception {
        try (Database database = Mimir.open(dir, RELAXED);
                Session first = database.connect();
                Session second = database.connect();
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            first.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT)").close();
            first.execute("INSERT INTO t VALUES (1, 0), (2, 0)").close();
            first.execute("BEGIN").close();
            second.execute("BEGIN").close();
            assertThat(count(first, "UPDATE t SET v = 1 WHERE id = 1")).isEqualTo(1);
            assertThat(count(second, "UPDATE t SET v = 2 WHERE id = 2")).isEqualTo(1);
            Future<String> blocked = pool.submit(() -> {
                String result = outcome(second, "UPDATE t SET v = 2 WHERE id = 1");
                second.execute("ok".equals(result) ? "COMMIT" : "ROLLBACK").close();
                return result;
            });
            String mine = outcome(first, "UPDATE t SET v = 1 WHERE id = 2");
            first.execute("ok".equals(mine) ? "COMMIT" : "ROLLBACK").close();
            String theirs = blocked.get(60, TimeUnit.SECONDS);
            assertThat(List.of(mine, theirs)).containsExactlyInAnyOrder("ok", "40P01");
            assertThat(scalar(first, "SELECT sum(v) FROM t")).isEqualTo("ok".equals(mine) ? 2 : 4);
        }
    }

    private static String outcome(Session session, String sql) {
        try {
            session.execute(sql).close();
            return "ok";
        } catch (MimirException e) {
            return e.sqlState();
        }
    }

    @Test
    void aWriterWaitsForTheTransactionHoldingItsRow() throws Exception {
        try (Database database = Mimir.open(dir, RELAXED);
                Session holder = database.connect();
                Session waiter = database.connect();
                Session reader = database.connect();
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            holder.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT)").close();
            holder.execute("INSERT INTO t VALUES (1, 0)").close();
            holder.execute("BEGIN").close();
            assertThat(count(holder, "UPDATE t SET v = v + 1 WHERE id = 1")).isEqualTo(1);
            holder.execute("INSERT INTO t VALUES (2, 0)").close();
            Future<Long> update = pool.submit(() -> count(waiter, "UPDATE t SET v = v + 10 WHERE id = 1"));
            assertThat(scalar(reader, "SELECT v FROM t WHERE id = 1")).isZero();
            holder.execute("COMMIT").close();
            assertThat(update.get(60, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(scalar(holder, "SELECT v FROM t WHERE id = 1")).isEqualTo(11);

            holder.execute("BEGIN").close();
            holder.execute("INSERT INTO t VALUES (3, 0)").close();
            Future<String> insert = pool.submit(() -> outcome(waiter, "INSERT INTO t VALUES (3, 1)"));
            holder.execute("ROLLBACK").close();
            assertThat(insert.get(60, TimeUnit.SECONDS)).isEqualTo("ok");
            assertThat(scalar(holder, "SELECT v FROM t WHERE id = 3")).isEqualTo(1);
        }
    }

    @Test
    void aReferencingRowNeverOutlivesTheRowItReferences() throws Exception {
        String[] actions = {"", " ON DELETE CASCADE ON UPDATE CASCADE", " ON DELETE SET NULL ON UPDATE SET NULL"};
        String[] levels = {"READ COMMITTED", "REPEATABLE READ"};
        for (int run = 0; run < actions.length * levels.length; run++) {
            String action = actions[run % actions.length];
            String level = levels[run % levels.length];
            try (Database database = Mimir.open(dir.resolve("references-" + run), RELAXED);
                    Session session = database.connect()) {
                session.execute("CREATE TABLE parent (id INT PRIMARY KEY)").close();
                session.execute("CREATE TABLE child (id INT PRIMARY KEY, parent INT REFERENCES parent" + action + ")")
                        .close();
                session.execute("CREATE INDEX child_parent ON child (parent)").close();
                AtomicInteger next = new AtomicInteger();
                List<Integer> stored = onAllThreads(database, (worker, thread) -> churn(worker, thread, level, next));
                String where = action + " under " + level;
                assertThat(stored.stream().mapToInt(Integer::intValue).sum())
                        .as("referencing rows stored with%s", where)
                        .isPositive();
                assertThat(scalar(session, ORPHANS))
                        .as("referencing rows without their referenced row with%s", where)
                        .isZero();
            }
        }
    }

    /** Changes referenced rows on some threads and referencing rows on the others; counts the latter stored. */
    private static int churn(Session session, int thread, String level, AtomicInteger next) {
        int stored = 0;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int round = 0; round < 1000; round++) {
            String sql = thread % 3 == 0 ? referencedChange(random) : referencingChange(random, next);
            session.execute("BEGIN ISOLATION LEVEL " + level).close();
            String result = outcome(session, sql);
            if ("ok".equals(result) && random.nextBoolean()) {
                result = outcome(session, "SELECT count(*) FROM child WHERE parent = " + random.nextInt(KEYS));
            }
            boolean commit = "ok".equals(result) && random.nextInt(3) > 0;
            session.execute(commit ? "COMMIT" : "ROLLBACK").close();
            assertThat(result).isIn("ok", "23503", "23505", "40001", "40P01");
            stored += commit && sql.startsWith("INSERT INTO child") ? 1 : 0;
            if (round % 10 == 0) {
                assertThat(scalar(session, ORPHANS))
                        .as("referencing rows without their referenced row")
                        .isZero();
            }
        }
        return stored;
    }

    private static String referencedChange(ThreadLocalRandom random) {
        int key = random.nextInt(KEYS);
        List<String> changes = List.of(
                "DELETE FROM parent WHERE id = " + key,
                "UPDATE parent SET id = id + " + KEYS + " WHERE id = " + key,
                "UPDATE parent SET id = id - " + KEYS + " WHERE id = " + (key + KEYS),
                "INSERT INTO parent VALUES (" + key + ") ON CONFLICT DO NOTHING");
        return changes.get(random.nextInt(changes.size()));
    }

    private static String referencingChange(ThreadLocalRandom random, AtomicInteger next) {
        int key = random.nextInt(KEYS);
        return random.nextBoolean()
                ? "UPDATE child SET parent = " + key + " WHERE id = " + random.nextInt(next.get() + 1)
                : "INSERT INTO child VALUES (" + next.incrementAndGet() + ", " + key + ")";
    }

    @Test
    void aForeignKeyCheckWaitsForTheTransactionThatDecidesIt() throws Exception {
        try (Database database = Mimir.open(dir, RELAXED);
                Session holder = database.connect();
                Session waiter = database.connect();
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            holder.execute("CREATE TABLE parent (id INT PRIMARY KEY, v INT)").close();
            holder.execute("CREATE TABLE child (id INT PRIMARY KEY, parent INT REFERENCES parent)")
                    .close();
            holder.execute("INSERT INTO parent VALUES (1, 0), (2, 0), (3, 0)").close();

            holder.execute("BEGIN").close();
            assertThat(count(holder, "DELETE FROM parent WHERE id = 1")).isEqualTo(1);
            Future<String> orphan = pool.submit(() -> outcome(waiter, "INSERT INTO child VALUES (10, 1)"));
            assertThat(orphan).as("waits for the delete").isNotDone();
            holder.execute("COMMIT").close();
            assertThat(orphan.get(60, TimeUnit.SECONDS)).isEqualTo("23503");

            holder.execute("BEGIN").close();
            assertThat(count(holder, "DELETE FROM parent WHERE id = 2")).isEqualTo(1);
            Future<String> kept = pool.submit(() -> outcome(waiter, "INSERT INTO child VALUES (20, 2)"));
            holder.execute("ROLLBACK").close();
            assertThat(kept.get(60, TimeUnit.SECONDS)).isEqualTo("ok");

            holder.execute("BEGIN").close();
            holder.execute("INSERT INTO child VALUES (30, 3)").close();
            Future<String> delete = pool.submit(() -> outcome(waiter, "DELETE FROM parent WHERE id = 3"));
            holder.execute("COMMIT").close();
            assertThat(delete.get(60, TimeUnit.SECONDS)).isEqualTo("23503");
            assertThat(scalar(holder, "SELECT count(*) FROM parent")).isEqualTo(2);
            assertThat(scalar(holder, "SELECT count(*) FROM child")).isEqualTo(2);
        }
    }

    @Test
    void aWaitForALockEndsAtTheLockTimeout() throws Exception {
        try (Database database = Mimir.open(dir, RELAXED);
                Session holder = database.connect();
                Session waiter = database.connect()) {
            holder.execute("CREATE TABLE parent (id INT PRIMARY KEY, v INT)").close();
            holder.execute("CREATE TABLE child (id INT PRIMARY KEY, parent INT REFERENCES parent)")
                    .close();
            holder.execute("INSERT INTO parent VALUES (1, 0), (2, 0)").close();
            assertThat(waiter.lockTimeout()).isEqualTo(Duration.ZERO);
            waiter.lockTimeout(Duration.ofMillis(150));

            holder.execute("BEGIN").close();
            assertThat(count(holder, "UPDATE parent SET v = 1 WHERE id = 1")).isEqualTo(1);
            assertThat(count(holder, "DELETE FROM parent WHERE id = 2")).isEqualTo(1);
            long started = System.nanoTime();
            assertThat(outcome(waiter, "UPDATE parent SET v = 2 WHERE id = 1")).isEqualTo("55P03");
            assertThat(outcome(waiter, "INSERT INTO parent VALUES (2, 9)")).isEqualTo("55P03");
            assertThat(outcome(waiter, "INSERT INTO child VALUES (1, 2)")).isEqualTo("55P03");
            assertThat(outcome(waiter, "CREATE INDEX parent_v ON parent (v)")).isEqualTo("55P03");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofMillis(500), LONG);
            assertThat(scalar(waiter, "SELECT count(*) FROM parent")).isEqualTo(2);
            holder.execute("COMMIT").close();

            assertThat(scalar(waiter, "SELECT v FROM parent WHERE id = 1")).isEqualTo(1);
            assertThat(outcome(waiter, "UPDATE parent SET v = 2 WHERE id = 1")).isEqualTo("ok");
            assertThat(outcome(waiter, "CREATE INDEX parent_v ON parent (v)")).isEqualTo("ok");

            waiter.execute("BEGIN").close();
            waiter.execute("SAVEPOINT before").close();
            holder.execute("BEGIN").close();
            holder.execute("UPDATE parent SET v = 3 WHERE id = 1").close();
            assertThat(outcome(waiter, "UPDATE parent SET v = 4 WHERE id = 1")).isEqualTo("55P03");
            assertThat(outcome(waiter, "SELECT 1")).isEqualTo("25P02");
            waiter.execute("ROLLBACK TO before").close();
            holder.execute("ROLLBACK").close();
            assertThat(outcome(waiter, "UPDATE parent SET v = 4 WHERE id = 1")).isEqualTo("ok");
            waiter.execute("COMMIT").close();
            assertThat(scalar(holder, "SELECT v FROM parent WHERE id = 1")).isEqualTo(4);
        }
    }

    @Test
    void aWaitingStatementStopsWhenCancelledOrTimedOut() throws Exception {
        try (Database database = Mimir.open(dir, RELAXED);
                Session holder = database.connect();
                Session waiter = database.connect();
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            holder.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT)").close();
            holder.execute("INSERT INTO t VALUES (1, 0)").close();
            waiter.cancel();
            assertThat(outcome(waiter, "UPDATE t SET v = v + 1 WHERE id = 1")).isEqualTo("ok");

            holder.execute("BEGIN").close();
            holder.execute("UPDATE t SET v = 10 WHERE id = 1").close();
            Future<String> blocked = pool.submit(() -> outcome(waiter, "UPDATE t SET v = 20 WHERE id = 1"));
            assertThatThrownBy(() -> blocked.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            waiter.cancel();
            assertThat(blocked.get(60, TimeUnit.SECONDS)).isEqualTo("57014");

            waiter.statementTimeout(Duration.ofMillis(150));
            assertThat(outcome(waiter, "DELETE FROM t WHERE id = 1")).isEqualTo("57014");
            waiter.statementTimeout(Duration.ZERO);
            holder.execute("COMMIT").close();
            assertThat(outcome(waiter, "UPDATE t SET v = v + 1 WHERE id = 1")).isEqualTo("ok");
            assertThat(scalar(holder, "SELECT v FROM t WHERE id = 1")).isEqualTo(11);
        }
    }

    @Test
    void aRunningStatementStopsWhenCancelledOrTimedOut() throws Exception {
        String many = " FROM n a, n b, n c, n d";
        try (Database database = Mimir.open(dir, RELAXED);
                Session session = database.connect();
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            session.execute("CREATE TABLE n (i INT PRIMARY KEY)").close();
            session.execute("CREATE TABLE big (i INT)").close();
            for (int i = 0; i < 120; i++) {
                session.execute("INSERT INTO n VALUES (?)", i).close();
            }
            Future<String> insert = pool.submit(() -> outcome(session, "INSERT INTO big SELECT a.i" + many));
            assertThatThrownBy(() -> insert.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            session.cancel();
            assertThat(insert.get(60, TimeUnit.SECONDS)).isEqualTo("57014");
            assertThat(scalar(session, "SELECT count(*) FROM big")).isZero();

            session.statementTimeout(Duration.ofMillis(200));
            long started = System.nanoTime();
            assertThat(outcome(session, "SELECT count(*)" + many)).isEqualTo("57014");
            assertThat(outcome(session, "UPDATE n SET i = i WHERE i IN (SELECT a.i" + many + ")"))
                    .isEqualTo("57014");
            assertThat(outcome(session, "CREATE TABLE copy (i INT)")).isEqualTo("ok");
            assertThatThrownBy(() -> {
                        try (Result rows = session.execute("SELECT a.i" + many)) {
                            while (rows.next()) {
                                assertThat(rows.get(0)).isNotNull();
                            }
                        }
                    })
                    .isInstanceOfSatisfying(
                            MimirException.class, e -> assertThat(e.sqlState()).isEqualTo("57014"));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(LONG);
            session.statementTimeout(Duration.ZERO);
            assertThat(scalar(session, "SELECT count(*) FROM n")).isEqualTo(120);
        }
    }

    @FunctionalInterface
    private interface Worker<T> {
        T work(Session session, int thread);
    }
}
