package be.imgn.mimir.engine;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.mimir.Database;
import be.imgn.mimir.DatabaseOptions;
import be.imgn.mimir.Durability;
import be.imgn.mimir.Mimir;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.Result;
import be.imgn.mimir.Session;
import be.imgn.mimir.wal.FileWal;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs random work against a database and an in-memory model, crashes the database at random moments — losing and
 * tearing page writes that were not synced and cutting the log somewhere after its last forced byte — and checks that
 * what recovery brings back is exactly what had been committed.
 */
class CrashRecoveryTest {

    private static final int FRAMES = 16;
    private static final int KEYS = 3000;

    @TempDir
    Path temp;

    private final Random random = new Random();
    private TreeMap<Integer, Integer> committed = new TreeMap<>();
    private TreeMap<Integer, Integer> working = new TreeMap<>();
    private final Deque<TreeMap<Integer, Integer>> savepoints = new ArrayDeque<>();
    private boolean inBlock;
    private boolean indexed;
    private boolean extraTable;
    private boolean extraCommitted;
    private boolean indexCommitted;
    private int lost;
    private int torn;

    @Test
    void recoversExactlyWhatWasCommitted() throws IOException {
        for (long seed = 1; seed <= 6; seed++) {
            run(seed, temp.resolve("seed" + seed));
        }
        assertThat(lost).as("page writes lost in crashes").isPositive();
        assertThat(torn).as("page writes torn in crashes").isPositive();
    }

    private void run(long seed, Path root) throws IOException {
        random.setSeed(seed);
        committed = new TreeMap<>();
        indexCommitted = false;
        extraCommitted = false;
        Path directory = root.resolve("run0");
        for (int crash = 0; crash < 6; crash++) {
            FaultyPageStore[] store = new FaultyPageStore[1];
            Engine engine = open(directory, store);
            Session session = engine.connect();
            Session abandoned = engine.connect();
            verify(session, "seed " + seed + " crash " + crash);
            if (crash == 0) {
                session.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL)")
                        .close();
            }
            working = new TreeMap<>(committed);
            indexed = indexCommitted;
            extraTable = extraCommitted;
            inBlock = false;
            savepoints.clear();
            int steps = 300 + random.nextInt(600);
            for (int i = 0; i < steps; i++) {
                step(session, engine);
            }
            leaveOpenWork(abandoned);
            Path next = root.resolve("run" + (crash + 1));
            crash(engine, store[0], directory, next);
            lost += store[0].lost();
            torn += store[0].torn();
            engine.abandon();
            directory = next;
        }
        try (Database database = Mimir.open(directory);
                Session session = database.connect()) {
            verify(session, "seed " + seed + " final");
            session.execute("VACUUM").close();
            verify(session, "seed " + seed + " after vacuum");
        }
        try (Database database = Mimir.open(directory);
                Session session = database.connect()) {
            verify(session, "seed " + seed + " after a clean reopen");
        }
    }

    /**
     * A transaction in another session that never ends: nothing of it may survive a crash. It starts last because a
     * writing transaction keeps tables and indexes from being created or dropped.
     */
    private void leaveOpenWork(Session abandoned) {
        abandoned.execute("BEGIN").close();
        for (int i = 0; i < 5; i++) {
            abandoned
                    .execute("INSERT INTO t VALUES (?, 0)", 1_000_000 + random.nextInt(1_000_000))
                    .close();
        }
    }

    private void step(Session session, Engine engine) {
        int choice = random.nextInt(100);
        if (choice < 40) {
            write(session, "INSERT INTO t VALUES (?, ?) ON CONFLICT (id) DO UPDATE SET v = excluded.v", true);
        } else if (choice < 55) {
            write(session, "UPDATE t SET v = v + ? WHERE id BETWEEN ? AND ? + 20", false);
        } else if (choice < 68) {
            int from = random.nextInt(KEYS);
            session.execute("DELETE FROM t WHERE id BETWEEN ? AND ?", from, from + 5)
                    .close();
            working.subMap(from, true, from + 5, true).clear();
            commitIfAuto();
        } else if (choice < 86) {
            transaction(session);
        } else if (choice < 94) {
            define(session);
        } else if (choice < 97) {
            engine.checkpoint();
        } else if (!inBlock) {
            session.execute("VACUUM").close();
        }
    }

    private void write(Session session, String sql, boolean upsert) {
        int key = random.nextInt(KEYS);
        int value = random.nextInt(1000);
        if (upsert) {
            session.execute(sql, key, value).close();
            working.put(key, value);
        } else {
            session.execute(sql, value, key, key).close();
            working.subMap(key, true, key + 20, true).replaceAll((k, v) -> v + value);
        }
        commitIfAuto();
    }

    private void commitIfAuto() {
        if (!inBlock) {
            committed = new TreeMap<>(working);
        }
    }

    private void transaction(Session session) {
        int choice = random.nextInt(6);
        if (!inBlock) {
            session.execute("BEGIN").close();
            inBlock = true;
        } else if (choice < 2) {
            session.execute("COMMIT").close();
            committed = new TreeMap<>(working);
            endBlock();
        } else if (choice == 2) {
            session.execute("ROLLBACK").close();
            working = new TreeMap<>(committed);
            endBlock();
        } else if (choice == 3 || savepoints.isEmpty()) {
            session.execute("SAVEPOINT s" + savepoints.size()).close();
            savepoints.push(new TreeMap<>(working));
        } else if (choice == 4) {
            session.execute("ROLLBACK TO s" + (savepoints.size() - 1)).close();
            working = new TreeMap<>(savepoints.peek());
        } else {
            failingStatement(session);
        }
    }

    /** A statement that fails after changing rows; the block is then rolled back to its newest savepoint. */
    private void failingStatement(Session session) {
        try {
            session.execute("UPDATE t SET v = v / (id - (SELECT max(id) FROM t))")
                    .close();
            assertThat(working).isEmpty();
        } catch (MimirException e) {
            assertThat(e.sqlState()).isEqualTo("22012");
        }
        session.execute("ROLLBACK TO s" + (savepoints.size() - 1)).close();
        working = new TreeMap<>(savepoints.peek());
    }

    private void endBlock() {
        inBlock = false;
        savepoints.clear();
    }

    private void define(Session session) {
        if (inBlock) {
            return;
        }
        if (random.nextBoolean()) {
            session.execute(indexed ? "DROP INDEX t_v" : "CREATE INDEX t_v ON t (v)")
                    .close();
            indexed = !indexed;
            indexCommitted = indexed;
        } else if (extraTable) {
            session.execute("DROP TABLE extra").close();
            extraTable = false;
            extraCommitted = false;
        } else {
            session.execute("CREATE TABLE extra (k TEXT PRIMARY KEY, n INT UNIQUE)")
                    .close();
            session.execute("INSERT INTO extra VALUES ('a', 1), ('b', 2)").close();
            extraTable = true;
            extraCommitted = true;
        }
    }

    /** Copies the database as a crash would leave it on disk. */
    private void crash(Engine engine, FaultyPageStore store, Path from, Path to) throws IOException {
        FileWal wal = engine.log();
        long forced = wal.forced();
        long cut = forced + random.nextLong(wal.written() - forced + 1);
        store.crash(random);
        copy(from.resolve("data.mimir"), from.resolve("wal"), to, cut);
    }

    /** Builds a database directory from a data file and the log of another directory, cut at a position. */
    private static void copy(Path data, Path log, Path to, long cut) throws IOException {
        Files.createDirectories(to.resolve("wal"));
        Files.copy(data, to.resolve("data.mimir"));
        List<Path> segments;
        try (Stream<Path> files = Files.list(log)) {
            segments = files.toList();
        }
        long cutSegment = cut / FileWal.SEGMENT_SIZE;
        for (Path segment : segments) {
            String name = segment.getFileName().toString();
            long number = Long.parseLong(name.substring(0, name.indexOf('.')));
            if (number > cutSegment) {
                continue;
            }
            Path copy = to.resolve("wal").resolve(name);
            Files.copy(segment, copy);
            if (number == cutSegment) {
                try (FileChannel channel = FileChannel.open(copy, StandardOpenOption.WRITE)) {
                    channel.truncate(Math.min(channel.size(), cut % FileWal.SEGMENT_SIZE));
                }
            }
        }
    }

    private Engine open(Path directory, FaultyPageStore[] store) throws IOException {
        Files.createDirectories(directory);
        return Engine.open(directory, DatabaseOptions.defaults(), FRAMES, inner -> {
            store[0] = new FaultyPageStore(inner);
            return store[0];
        });
    }

    @Test
    void relaxedDurabilityLosesOnlyTheLatestCommits() throws IOException {
        losesOnlyTheLatestCommits(Durability.RELAXED);
    }

    @Test
    void asyncDurabilityLosesOnlyTheLatestCommits() throws IOException {
        losesOnlyTheLatestCommits(Durability.ASYNC);
    }

    @Test
    void asyncCommitsReachTheDiskSoonAndAtClose() throws Exception {
        DatabaseOptions async = DatabaseOptions.defaults().durability(Durability.ASYNC);
        Path home = temp.resolve("async-idle");
        Files.createDirectories(home);
        Engine engine = Engine.open(home, async);
        try (Session session = engine.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY)").close();
            session.execute("INSERT INTO t VALUES (1)").close();
            long end = engine.log().end();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (engine.log().forced() < end && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(10);
            }
            assertThat(engine.log().forced()).as("forced by the log writer").isGreaterThanOrEqualTo(end);
            for (int i = 2; i <= 500; i++) {
                session.execute("INSERT INTO t VALUES (?)", i).close();
            }
        }
        engine.close();
        try (Database database = Mimir.open(home, async);
                Session session = database.connect()) {
            assertThat(rows(session, "SELECT count(*), max(id) FROM t")).containsExactly("500|500");
        }
    }

    private void losesOnlyTheLatestCommits(Durability durability) throws IOException {
        random.setSeed(17);
        DatabaseOptions relaxed = DatabaseOptions.defaults().durability(durability);
        for (int round = 0; round < 5; round++) {
            Path home = temp.resolve(durability + "-" + round);
            Files.createDirectories(home);
            FaultyPageStore[] store = new FaultyPageStore[1];
            Engine engine = Engine.open(home, relaxed, FRAMES, inner -> {
                store[0] = new FaultyPageStore(inner);
                return store[0];
            });
            Session session = engine.connect();
            session.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL)")
                    .close();
            engine.log().force(engine.log().end());
            List<List<String>> histories = new ArrayList<>();
            TreeMap<Integer, Integer> model = new TreeMap<>();
            histories.add(List.of());
            int commits = 50 + random.nextInt(300);
            for (int i = 0; i < commits; i++) {
                int key = random.nextInt(60);
                session.execute("INSERT INTO t VALUES (?, ?) ON CONFLICT (id) DO UPDATE SET v = excluded.v", key, i)
                        .close();
                model.put(key, i);
                List<String> rows = new ArrayList<>();
                model.forEach((k, v) -> rows.add(k + "|" + v));
                histories.add(rows);
            }
            Path copy = temp.resolve(durability + "-copy" + round);
            crash(engine, store[0], home, copy);
            engine.abandon();
            try (Database database = Mimir.open(copy);
                    Session recovered = database.connect()) {
                List<String> rows = rows(recovered, "SELECT id, v FROM t WHERE id >= 0 ORDER BY id");
                assertThat(histories).as("round %d", round).contains(rows);
                assertThat(rows(recovered, "SELECT id, v FROM t ORDER BY id")).isEqualTo(rows);
            }
        }
    }

    @Test
    void aDefinitionCutShortByACrashLeavesNoTrace() throws IOException {
        random.setSeed(11);
        Path home = temp.resolve("ddl");
        FaultyPageStore[] store = new FaultyPageStore[1];
        Engine engine = open(home, store);
        Session session = engine.connect();
        session.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL)").close();
        session.execute("BEGIN").close();
        for (int i = 0; i < 1500; i++) {
            session.execute("INSERT INTO t VALUES (?, ?)", i, i * 7).close();
        }
        session.execute("COMMIT").close();
        engine.checkpoint();
        Path base = temp.resolve("base.mimir");
        Files.copy(home.resolve("data.mimir"), base);
        List<String> states = new ArrayList<>(List.of("t=1500 index=false u=false"));
        List<Long> ends = new ArrayList<>(List.of(engine.log().end()));
        String[] definitions = {
            "CREATE TABLE u (k TEXT PRIMARY KEY, n INT UNIQUE)", "CREATE UNIQUE INDEX t_v ON t (v)", "DROP TABLE t",
        };
        String[] after = {"t=1500 index=false u=true", "t=1500 index=true u=true", "t=-1 index=false u=true"};
        for (int i = 0; i < definitions.length; i++) {
            session.execute(definitions[i]).close();
            states.add(after[i]);
            ends.add(engine.log().end());
        }
        engine.log().force(engine.log().end());
        int copies = 0;
        for (int i = 1; i < ends.size(); i++) {
            long from = ends.get(i - 1);
            long to = ends.get(i);
            for (int n = 0; n < 6; n++) {
                long cut = n == 0 ? to : from + random.nextLong(to - from);
                Path copy = temp.resolve("ddl-copy" + copies++);
                copy(base, home.resolve("wal"), copy, cut);
                try (Database database = Mimir.open(copy);
                        Session recovered = database.connect()) {
                    assertThat(state(recovered))
                            .as("cut at %d in %d..%d", cut, from, to)
                            .isEqualTo(states.get(n == 0 ? i : i - 1));
                }
            }
        }
        engine.abandon();
    }

    private static String state(Session session) {
        long rows = -1;
        boolean index = false;
        if (tableExists(session, "t")) {
            rows = Long.parseLong(rows(session, "SELECT count(*) FROM t").get(0));
            assertThat(rows(session, "SELECT count(*) FROM t WHERE id >= 0")).containsExactly(Long.toString(rows));
            index = String.join(" ", rows(session, "EXPLAIN SELECT id FROM t WHERE v = 7"))
                    .contains("t_v");
            assertThat(rows(session, "SELECT id FROM t WHERE v = 7")).containsExactly("1");
        }
        boolean extra = tableExists(session, "u");
        if (extra) {
            session.execute("INSERT INTO u VALUES ('k', 1)").close();
            assertThat(rows(session, "SELECT k FROM u WHERE n = 1")).containsExactly("k");
        }
        return "t=" + rows + " index=" + index + " u=" + extra;
    }

    @Test
    void aCascadeCutShortByACrashIsUndoneWhole() throws IOException {
        random.setSeed(29);
        for (int round = 0; round < 4; round++) {
            Path home = temp.resolve("cascade" + round);
            FaultyPageStore[] store = new FaultyPageStore[1];
            Engine engine = open(home, store);
            Session session = engine.connect();
            session.execute("CREATE TABLE team (id INT PRIMARY KEY)").close();
            session.execute("CREATE TABLE member (id INT PRIMARY KEY, team INT NOT NULL"
                            + " REFERENCES team ON DELETE CASCADE ON UPDATE CASCADE, pad TEXT)")
                    .close();
            session.execute("CREATE TABLE task (id INT PRIMARY KEY, member INT REFERENCES member ON DELETE SET NULL)")
                    .close();
            session.execute("CREATE INDEX member_team ON member (team)").close();
            session.execute("BEGIN").close();
            for (int i = 0; i < 1500; i++) {
                session.execute("INSERT INTO team VALUES (?) ON CONFLICT DO NOTHING", i % 30)
                        .close();
                session.execute("INSERT INTO member VALUES (?, ?, ?)", i, i % 30, "x".repeat(40))
                        .close();
                session.execute("INSERT INTO task VALUES (?, ?), (?, ?)", 2 * i, i, 2 * i + 1, i)
                        .close();
            }
            session.execute("COMMIT").close();
            int steps = 3 + random.nextInt(12);
            for (int step = 0; step < steps; step++) {
                int team = random.nextInt(30);
                String change = random.nextBoolean() ? "DELETE FROM team" : "UPDATE team SET id = id + 100";
                session.execute(change + " WHERE id = ?", team).close();
            }
            String before = references(session);
            session.execute("BEGIN").close();
            session.execute("UPDATE team SET id = id + 1000 WHERE id % 2 = 0").close();
            session.execute("DELETE FROM team WHERE id % 3 = 0").close();
            assertThat(references(session)).isNotEqualTo(before);
            Path copy = temp.resolve("cascade-copy" + round);
            crash(engine, store[0], home, copy);
            engine.abandon();
            try (Database database = Mimir.open(copy);
                    Session recovered = database.connect()) {
                assertThat(references(recovered)).as("round %d", round).isEqualTo(before);
                recovered.execute("DELETE FROM team WHERE id % 2 = 1").close();
                assertThat(references(recovered))
                        .as("round %d, after more work", round)
                        .contains("orphans=0|0");
                recovered.execute("VACUUM").close();
                assertThat(references(recovered))
                        .as("round %d, after vacuum", round)
                        .contains("orphans=0|0");
            }
        }
    }

    /** The sizes and contents of the tables of the cascade test, and how many rows reference nothing. */
    private static String references(Session session) {
        return "team=" + rows(session, "SELECT count(*), coalesce(sum(id), 0) FROM team")
                + " member=" + rows(session, "SELECT count(*), coalesce(sum(team), 0) FROM member")
                + " task=" + rows(session, "SELECT count(*), count(member) FROM task")
                + " orphans="
                + rows(
                                session,
                                "SELECT (SELECT count(*) FROM member m WHERE NOT EXISTS"
                                        + " (SELECT 1 FROM team t WHERE t.id = m.team)),"
                                        + " (SELECT count(*) FROM task k WHERE k.member IS NOT NULL AND NOT EXISTS"
                                        + " (SELECT 1 FROM member m WHERE m.id = k.member))")
                        .get(0);
    }

    @Test
    void anAlterationCutShortByACrashLeavesNoTrace() throws IOException {
        random.setSeed(31);
        Path home = temp.resolve("alter");
        FaultyPageStore[] store = new FaultyPageStore[1];
        Engine engine = open(home, store);
        Session session = engine.connect();
        session.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL, s TEXT)")
                .close();
        session.execute("CREATE INDEX t_v ON t (v)").close();
        session.execute("CREATE TABLE c (id INT PRIMARY KEY, t INT REFERENCES t ON DELETE CASCADE)")
                .close();
        session.execute("BEGIN").close();
        for (int i = 0; i < 1200; i++) {
            session.execute("INSERT INTO t VALUES (?, ?, ?)", i, i % 50, "s" + i)
                    .close();
            session.execute("INSERT INTO c VALUES (?, ?)", i, i).close();
        }
        session.execute("COMMIT").close();
        session.execute("UPDATE t SET v = v + 1 WHERE id % 7 = 0").close();
        session.execute("DELETE FROM t WHERE id % 11 = 0").close();
        engine.checkpoint();
        Path base = temp.resolve("alter-base.mimir");
        Files.copy(home.resolve("data.mimir"), base);
        List<String> states = new ArrayList<>(List.of(schemaAndRows(session)));
        List<Long> ends = new ArrayList<>(List.of(engine.log().end()));
        String[] alterations = {
            "ALTER TABLE t ADD COLUMN w INT DEFAULT 7, ADD CHECK (v >= 0)",
            "ALTER TABLE t ALTER COLUMN v TYPE BIGINT USING v * 2, DROP COLUMN s",
            "ALTER TABLE t RENAME COLUMN id TO key",
            "ALTER TABLE t RENAME TO t2",
            "ALTER TABLE t2 ADD CONSTRAINT t2_w UNIQUE (key, w), DROP CONSTRAINT t_check",
            "ALTER TABLE c DROP CONSTRAINT c_t_fkey, ADD COLUMN note TEXT DEFAULT 'n'",
        };
        for (String alteration : alterations) {
            session.execute(alteration).close();
            states.add(schemaAndRows(session));
            ends.add(engine.log().end());
        }
        assertThat(states).doesNotHaveDuplicates();
        engine.log().force(engine.log().end());
        int copies = 0;
        for (int i = 1; i < ends.size(); i++) {
            long from = ends.get(i - 1);
            long to = ends.get(i);
            for (int n = 0; n < 5; n++) {
                long cut = n == 0 ? to : from + random.nextLong(to - from);
                Path copy = temp.resolve("alter-copy" + copies++);
                copy(base, home.resolve("wal"), copy, cut);
                try (Database database = Mimir.open(copy);
                        Session recovered = database.connect()) {
                    assertThat(schemaAndRows(recovered))
                            .as("%s cut at %d in %d..%d", alterations[i - 1], cut, from, to)
                            .isEqualTo(states.get(n == 0 ? i : i - 1));
                    recovered.execute("INSERT INTO c (id) VALUES (-1)").close();
                    recovered.execute("VACUUM").close();
                }
            }
        }
        engine.abandon();
    }

    /** The columns, indexes and foreign keys of every table, and a digest of the rows of each. */
    private static String schemaAndRows(Session session) {
        StringBuilder state = new StringBuilder();
        state.append(rows(
                session,
                "SELECT table_name, column_name, data_type, is_nullable, column_default"
                        + " FROM information_schema.columns ORDER BY table_name, ordinal_position"));
        state.append(rows(
                session,
                "SELECT index_name, column_name, is_unique FROM mimir_catalog.index_columns"
                        + " ORDER BY index_name, ordinal_position"));
        state.append(rows(
                session,
                "SELECT constraint_name, table_name, column_name, referenced_table_name, referenced_column_name"
                        + " FROM mimir_catalog.foreign_keys ORDER BY constraint_name"));
        for (String table : rows(session, "SELECT table_name FROM information_schema.tables ORDER BY table_name")) {
            List<String> all = rows(session, "SELECT * FROM " + table + " ORDER BY 1");
            state.append(' ')
                    .append(table)
                    .append('=')
                    .append(all.size())
                    .append('#')
                    .append(all.hashCode());
        }
        return state.toString();
    }

    @Test
    void unfinishedWorkIsUndoneEvenIfRecoveryItselfCrashes() throws IOException {
        random.setSeed(13);
        Path home = temp.resolve("first");
        FaultyPageStore[] store = new FaultyPageStore[1];
        Engine engine = open(home, store);
        Session session = engine.connect();
        session.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL)").close();
        session.execute("CREATE INDEX t_v ON t (v)").close();
        indexCommitted = true;
        extraCommitted = false;
        committed = new TreeMap<>();
        session.execute("BEGIN").close();
        for (int i = 0; i < 1200; i++) {
            session.execute("INSERT INTO t VALUES (?, ?)", i, i % 1000).close();
            committed.put(i, i % 1000);
        }
        session.execute("COMMIT").close();
        engine.checkpoint();
        Path base = temp.resolve("before-recovery.mimir");
        Files.copy(home.resolve("data.mimir"), base);
        session.execute("BEGIN").close();
        session.execute("UPDATE t SET v = v + 1 WHERE v < 999").close();
        session.execute("DELETE FROM t WHERE id BETWEEN 100 AND 500").close();
        session.execute("SAVEPOINT s").close();
        session.execute("INSERT INTO t SELECT id + 5000, v FROM t").close();
        session.execute("ROLLBACK TO s").close();
        session.execute("INSERT INTO t VALUES (9001, 1), (9002, 2)").close();
        long crashed = engine.log().end();
        engine.log().force(crashed);
        Path second = temp.resolve("second");
        copy(base, home.resolve("wal"), second, crashed);
        engine.abandon();

        Engine recovering = open(second, store);
        long recovered = recovering.log().end();
        Session check = recovering.connect();
        verify(check, "after one recovery");
        recovering.log().force(recovered);
        assertThat(recovered).isGreaterThan(crashed);
        for (int n = 0; n < 10; n++) {
            long cut = n == 0 ? recovered : crashed + random.nextLong(recovered - crashed);
            Path copy = temp.resolve("recovery-copy" + n);
            copy(base, second.resolve("wal"), copy, cut);
            try (Database database = Mimir.open(copy);
                    Session again = database.connect()) {
                verify(again, "recovery cut at " + cut + " in " + crashed + ".." + recovered);
                again.execute("VACUUM").close();
                again.execute("INSERT INTO t VALUES (9001, 1)").close();
                again.execute("DELETE FROM t WHERE id = 9001").close();
                verify(again, "after more work");
            }
        }
        recovering.abandon();
    }

    private void verify(Session session, String when) {
        if (committed.isEmpty() && !tableExists(session, "t")) {
            return;
        }
        List<String> expected = new ArrayList<>();
        committed.forEach((key, value) -> expected.add(key + "|" + value));
        assertThat(rows(session, "SELECT id, v FROM t"))
                .as(when + ": heap")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(rows(session, "SELECT id, v FROM t WHERE id >= 0 ORDER BY id"))
                .as(when + ": primary key")
                .containsExactlyElementsOf(expected);
        assertThat(tableExists(session, "extra")).as(when + ": extra table").isEqualTo(extraCommitted);
        if (extraCommitted) {
            assertThat(rows(session, "SELECT k, n FROM extra WHERE n > 0 ORDER BY k"))
                    .as(when)
                    .containsExactly("a|1", "b|2");
        }
        String plan = String.join("\n", rows(session, "EXPLAIN SELECT id FROM t WHERE v = 5"));
        assertThat(plan.contains("t_v")).as(when + ": index t_v in " + plan).isEqualTo(indexCommitted);
        for (int value = 0; value < 1000; value += 97) {
            int wanted = value;
            long count = committed.values().stream().filter(v -> v == wanted).count();
            assertThat(rows(session, String.format(Locale.ROOT, "SELECT id FROM t WHERE v = %d", value)))
                    .as(when + ": v = " + value)
                    .hasSize((int) count);
        }
    }

    private static boolean tableExists(Session session, String table) {
        try {
            session.execute("SELECT 1 FROM " + table + " LIMIT 0").close();
            return true;
        } catch (MimirException e) {
            assertThat(e.sqlState()).isEqualTo("42P01");
            return false;
        }
    }

    private static List<String> rows(Session session, String sql) {
        List<String> rows = new ArrayList<>();
        try (Result result = session.execute(sql)) {
            while (result.next()) {
                StringBuilder row = new StringBuilder();
                for (int i = 0; i < result.columnCount(); i++) {
                    row.append(i == 0 ? "" : "|").append(result.get(i));
                }
                rows.add(row.toString());
            }
        }
        return rows;
    }
}
