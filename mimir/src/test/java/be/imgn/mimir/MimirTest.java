package be.imgn.mimir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MimirTest {

    @TempDir
    Path dir;

    @Test
    void parametersAndResultMetadata() {
        try (Database database = Mimir.open(dir);
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY, name VARCHAR(20), amount NUMERIC(10, 2), day DATE)")
                    .close();
            try (Result inserted = session.execute(
                    "INSERT INTO t VALUES (?, ?, ?, ?), (?, ?, ?, ?)",
                    1,
                    "one",
                    new BigDecimal("1.5"),
                    LocalDate.of(2026, 12, 1),
                    2L,
                    null,
                    2.25,
                    "2026-12-02")) {
                assertThat(inserted.updateCount()).isEqualTo(2);
                assertThat(inserted.columnCount()).isZero();
            }
            try (Result result = session.execute("SELECT id, name, amount, day FROM t WHERE id >= $1 ORDER BY id", 2)) {
                assertThat(result.columnCount()).isEqualTo(4);
                assertThat(result.columnName(2)).isEqualTo("amount");
                assertThat(result.columnType(0)).isEqualTo(DataType.of(TypeKind.INTEGER));
                assertThat(result.columnType(1)).isEqualTo(new DataType(TypeKind.TEXT, 20, 0));
                assertThat(result.columnType(2)).isEqualTo(new DataType(TypeKind.NUMERIC, 10, 2));
                assertThat(result.next()).isTrue();
                assertThat(result.get(0)).isEqualTo(2L);
                assertThat(result.get(1)).isNull();
                assertThat(result.get(2)).isEqualTo(new BigDecimal("2.25"));
                assertThat(result.get(3)).isEqualTo(LocalDate.of(2026, 12, 2));
                assertThat(result.next()).isFalse();
            }
            try (Result result =
                    session.execute("SELECT name FROM t WHERE name = ? AND day < ?", "one", "2027-01-01")) {
                assertThat(result.next()).isTrue();
                assertThat(result.get(0)).isEqualTo("one");
            }
            assertSqlState(() -> session.execute("SELECT $2", 1), "42P02");
            assertSqlState(() -> session.execute("SELECT ?", new Object()), "42804");
            assertSqlState(() -> session.execute("SELECT $1, ?", 1, 2), "42601");
            assertSqlState(() -> session.execute("SAVEPOINT s"), "25P01");
            assertSqlState(() -> session.execute("BEGIN ISOLATION LEVEL SERIALIZABLE"), "0A000");
        }
    }

    @Test
    void preparedStatementsRunManyTimes() {
        try (Database database = Mimir.open(dir);
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY, n INT)").close();
            try (PreparedQuery insert = session.prepare("INSERT INTO t VALUES (?, ?)");
                    PreparedQuery above = session.prepare(
                            "SELECT count(*) FROM t WHERE n > $1 AND n >= (SELECT min(n) FROM t) ORDER BY 1");
                    PreparedQuery constant = session.prepare("SELECT 1")) {
                assertThat(insert.parameterCount()).isEqualTo(2);
                assertThat(above.parameterCount()).isEqualTo(1);
                assertThat(constant.parameterCount()).isZero();
                assertThat(single(above.execute(0))).isEqualTo(0L);
                for (int i = 1; i <= 5; i++) {
                    assertThat(count(insert.execute(i, i * 10))).isEqualTo(1);
                    assertThat(single(above.execute(0))).isEqualTo((long) i);
                }
                assertThat(single(above.execute(25))).isEqualTo(3L);
                session.execute("DELETE FROM t WHERE n < 40").close();
                assertThat(single(above.execute(25))).isEqualTo(2L);
                assertSqlState(() -> above.execute(), "42P02");
                assertSqlState(() -> insert.execute(4, 0), "23505");
            }
            assertSqlState(() -> session.prepare("SELEC 1"), "42601");
        }
    }

    @Test
    void cachedPlansFollowSchemaChanges() {
        try (Database database = Mimir.open(dir);
                Session session = database.connect();
                Session other = database.connect()) {
            session.execute("CREATE TABLE t (a INT)").close();
            session.execute("INSERT INTO t VALUES (1), (2)").close();
            PreparedQuery all = session.prepare("SELECT * FROM t WHERE a = 2");
            try (Result result = all.execute()) {
                assertThat(result.columnCount()).isEqualTo(1);
                assertThat(result.next()).isTrue();
            }
            other.execute("CREATE INDEX t_a ON t (a)").close();
            assertThat(text(session.execute("EXPLAIN SELECT * FROM t WHERE a = 2")))
                    .contains("Index Scan");
            assertThat(single(all.execute())).isEqualTo(2L);
            other.execute("DROP TABLE t").close();
            assertSqlState(all::execute, "42P01");
            other.execute("CREATE TABLE t (b TEXT, a INT)").close();
            other.execute("INSERT INTO t VALUES ('x', 2)").close();
            try (Result result = all.execute()) {
                assertThat(result.columnCount()).isEqualTo(2);
                assertThat(result.columnName(0)).isEqualTo("b");
                assertThat(result.next()).isTrue();
                assertThat(result.get(0)).isEqualTo("x");
            }
            for (int i = 0; i < 600; i++) {
                assertThat(single(session.execute("SELECT a + " + i + " FROM t")))
                        .isEqualTo(2L + i);
            }
            assertThat(single(all.execute())).isEqualTo("x");
            all.close();
            assertSqlState(all::execute, "26000");
            Session shortLived = database.connect();
            PreparedQuery orphan = shortLived.prepare("SELECT 1");
            shortLived.close();
            assertSqlState(orphan::execute, "08003");
            assertSqlState(() -> shortLived.prepare("SELECT 1"), "08003");
        }
    }

    private static String text(Result result) {
        try (result) {
            StringBuilder text = new StringBuilder();
            while (result.next()) {
                text.append(result.get(0)).append('\n');
            }
            return text.toString();
        }
    }

    private static long count(Result result) {
        try (result) {
            return result.updateCount();
        }
    }

    private static @Nullable Object single(Result result) {
        try (result) {
            assertThat(result.next()).isTrue();
            Object value = result.get(0);
            assertThat(result.next()).isFalse();
            return value;
        }
    }

    @Test
    void definitionsGiveUpWhileAWritingTransactionIsOpen() {
        System.setProperty("mimir.schemaLockTimeoutMillis", "50");
        try (Database database = Mimir.open(dir);
                Session writer = database.connect();
                Session other = database.connect()) {
            writer.execute("CREATE TABLE t (id INT)").close();
            writer.execute("BEGIN").close();
            assertThat(text(writer.execute("SELECT id FROM t"))).isEmpty();
            other.execute("CREATE INDEX t_id ON t (id)").close();
            writer.execute("INSERT INTO t VALUES (1)").close();
            assertSqlState(() -> other.execute("DROP INDEX t_id"), "55P03");
            assertThat(count(other.execute("INSERT INTO t VALUES (2)"))).isEqualTo(1);
            writer.execute("COMMIT").close();
            other.execute("DROP INDEX t_id").close();
        } finally {
            System.clearProperty("mimir.schemaLockTimeoutMillis");
        }
    }

    @Test
    void resultsStreamThroughTheirSnapshot() {
        try (Database database = Mimir.open(dir);
                Session session = database.connect();
                Session other = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY, v INT)").close();
            session.execute("INSERT INTO t VALUES (1, 10), (2, 20), (3, 30)").close();
            Result first = session.execute("SELECT id, v FROM t");
            Result second = session.execute("SELECT id, v FROM t");
            assertThat(first.next()).isTrue();
            assertThat(first.get(1)).isEqualTo(10L);
            assertThat(count(session.execute("UPDATE t SET v = v + 1"))).isEqualTo(3);
            assertThat(count(other.execute("DELETE FROM t WHERE id = 3"))).isEqualTo(1);
            assertThat(count(other.execute("INSERT INTO t VALUES (4, 40)"))).isEqualTo(1);
            assertThat(text(first)).isEqualTo("2\n3\n");
            assertThat(first.next()).isFalse();
            assertThat(second.next()).isTrue();
            assertThat(second.next()).isTrue();
            assertThat(second.get(1)).isEqualTo(20L);
            second.close();
            assertThat(second.next()).isFalse();
            assertSqlState(() -> second.get(0), "24000");
            assertThat(text(session.execute("SELECT v FROM t ORDER BY id"))).isEqualTo("11\n21\n40\n");
        }
    }

    @Test
    void rollbacksAndErrorsEndOpenResults() {
        try (Database database = Mimir.open(dir);
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY)").close();
            session.execute("INSERT INTO t VALUES (1), (2), (3)").close();
            session.execute("BEGIN").close();
            session.execute("INSERT INTO t VALUES (4)").close();
            Result kept = session.execute("SELECT id FROM t");
            session.execute("COMMIT").close();
            assertThat(text(kept)).isEqualTo("1\n2\n3\n4\n");

            session.execute("BEGIN").close();
            session.execute("SAVEPOINT s").close();
            session.execute("INSERT INTO t VALUES (5)").close();
            Result doomed = session.execute("SELECT id FROM t");
            assertThat(doomed.next()).isTrue();
            session.execute("ROLLBACK TO s").close();
            assertSqlState(doomed::next, "24000");
            Result failing = session.execute("SELECT 6 / (id - 2) FROM t");
            assertThat(failing.next()).isTrue();
            assertSqlState(failing::next, "22012");
            assertThat(failing.next()).isFalse();
            assertSqlState(() -> session.execute("SELECT 1"), "25P02");
            session.execute("ROLLBACK").close();
            assertThat(text(session.execute("SELECT count(*) FROM t"))).isEqualTo("4\n");

            Session shortLived = database.connect();
            Result orphan = shortLived.execute("SELECT id FROM t");
            shortLived.close();
            assertSqlState(orphan::next, "24000");
        }
    }

    @Test
    void updatesReuseTheSpaceOfVacuumedVersions() throws Exception {
        long small = sizeAfterUpdates(dir.resolve("small"), 3_000);
        long large = sizeAfterUpdates(dir.resolve("large"), 60_000);
        assertThat(large)
                .as("%d bytes after 3000 updates, %d after 60000", small, large)
                .isLessThan(small * 3);
    }

    private static long sizeAfterUpdates(Path directory, int updates) throws Exception {
        try (Database database =
                        Mimir.open(directory, DatabaseOptions.defaults().durability(Durability.RELAXED));
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY, n INT, pad TEXT)")
                    .close();
            for (int i = 0; i < 10; i++) {
                session.execute("INSERT INTO t VALUES (?, 0, ?)", i, "x".repeat(100))
                        .close();
            }
            try (PreparedQuery update = session.prepare("UPDATE t SET n = n + 1 WHERE id = ?")) {
                for (int i = 0; i < updates; i++) {
                    assertThat(count(update.execute(i % 10))).isEqualTo(1);
                }
            }
            assertThat(text(session.execute("SELECT sum(n), count(*) FROM t WHERE n > 0")))
                    .isEqualTo(updates + "\n");
        }
        return Files.size(directory.resolve("data.mimir"));
    }

    @Test
    void aCopyOfARunningDatabaseOpensWithItsCommittedWorkOnly() throws Exception {
        Path copy = dir.resolve("copy");
        Path original = dir.resolve("original");
        try (Database database = Mimir.open(original);
                Session session = database.connect();
                Session open = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY, v TEXT)").close();
            session.execute("INSERT INTO t VALUES (1, 'kept'), (2, 'changed later')")
                    .close();
            session.execute("UPDATE t SET v = 'changed' WHERE id = 2").close();
            open.execute("BEGIN").close();
            open.execute("INSERT INTO t VALUES (3, 'never committed')").close();
            open.execute("DELETE FROM t WHERE id = 1").close();
            Files.createDirectories(copy.resolve("wal"));
            Files.copy(original.resolve("data.mimir"), copy.resolve("data.mimir"));
            try (Stream<Path> segments = Files.list(original.resolve("wal"))) {
                for (Path segment : segments.toList()) {
                    Files.copy(segment, copy.resolve("wal").resolve(segment.getFileName()));
                }
            }
        }
        for (int i = 0; i < 2; i++) {
            try (Database database = Mimir.open(copy);
                    Session session = database.connect()) {
                assertThat(text(session.execute("SELECT v FROM t WHERE id > 0 ORDER BY id")))
                        .isEqualTo("kept\nchanged\n");
                assertThat(count(session.execute("INSERT INTO t VALUES (3, 'new')")))
                        .isEqualTo(1);
                assertThat(count(session.execute("DELETE FROM t WHERE id = 3"))).isEqualTo(1);
            }
        }
    }

    @Test
    void aDirectoryIsOpenedByOneDatabaseAtATime() {
        try (Database database = Mimir.open(dir)) {
            assertSqlState(() -> Mimir.open(dir), "55006");
            database.connect().execute("CREATE TABLE t (id INT)").close();
        }
        try (Database database = Mimir.open(dir);
                Session session = database.connect()) {
            assertThat(text(session.execute("SELECT count(*) FROM t"))).isEqualTo("0\n");
        }
    }

    @Test
    void statementsTellTheirKindAndInsertsCanReturnKeys() {
        try (Database database = Mimir.open(dir);
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id BIGSERIAL PRIMARY KEY, name TEXT, at TIMESTAMP, moment TIMESTAMPTZ)")
                    .close();
            assertThat(session.prepare("SELECT 1").kind()).isEqualTo(StatementKind.QUERY);
            assertThat(session.prepare("UPDATE t SET name = 'x'").kind()).isEqualTo(StatementKind.ROWS);
            assertThat(session.prepare("TRUNCATE t").kind()).isEqualTo(StatementKind.ROWS);
            assertThat(session.prepare("CREATE INDEX i ON t (name)").kind()).isEqualTo(StatementKind.DEFINITION);
            assertThat(session.prepare("VACUUM").kind()).isEqualTo(StatementKind.UTILITY);
            assertThat(session.prepare("EXPLAIN SELECT 1").kind()).isEqualTo(StatementKind.UTILITY);
            assertThat(session.prepare("ROLLBACK TO s").kind()).isEqualTo(StatementKind.TRANSACTION);
            assertThat(session.prepare("SET TRANSACTION ISOLATION LEVEL READ COMMITTED")
                            .kind())
                    .isEqualTo(StatementKind.TRANSACTION);

            PreparedQuery keys = session.prepare("INSERT INTO t (name) VALUES (?), (?)", List.of());
            assertThat(keys.kind()).isEqualTo(StatementKind.ROWS);
            try (Result result = keys.execute("a", "b")) {
                assertThat(result.updateCount()).isEqualTo(2);
                assertThat(result.columnCount()).isEqualTo(1);
                assertThat(result.columnName(0)).isEqualTo("id");
                assertThat(text(result)).isEqualTo("1\n2\n");
            }
            PreparedQuery named = session.prepare("INSERT INTO t (name) VALUES ('c')", List.of("NAME", "Id"));
            try (Result result = named.execute()) {
                assertThat(result.columnName(0)).isEqualTo("name");
                assertThat(result.next()).isTrue();
                assertThat(result.get(1)).isEqualTo(3L);
            }
            assertThat(text(session.prepare("INSERT INTO t (name) VALUES ('d') RETURNING name", List.of("id"))
                            .execute()))
                    .isEqualTo("d\n");
            assertThat(text(session.prepare("SELECT count(*) FROM t", List.of("id"))
                            .execute()))
                    .isEqualTo("4\n");
            assertSqlState(
                    () -> session.prepare("INSERT INTO t (name) VALUES ('e')", List.of("nope"))
                            .execute(),
                    "42703");

            OffsetDateTime given = OffsetDateTime.of(2026, 12, 2, 10, 30, 0, 0, ZoneOffset.ofHours(5));
            session.execute("UPDATE t SET at = ?, moment = ? WHERE id = 1", given, given)
                    .close();
            try (Result result =
                    session.execute("SELECT at, moment FROM t WHERE at = ? AND moment = ?", given, given)) {
                assertThat(result.next()).isTrue();
                assertThat(result.get(0)).isEqualTo(given.toLocalDateTime());
                assertThat(result.get(1)).isEqualTo(given.toInstant());
            }
        }
    }

    @Test
    void aResultOutlivesTheTableItReads() {
        try (Database database = Mimir.open(dir);
                Session session = database.connect();
                Session other = database.connect()) {
            session.execute("CREATE TABLE t (id INT PRIMARY KEY)").close();
            session.execute("INSERT INTO t VALUES (1), (2), (3)").close();
            Result open = session.execute("SELECT id FROM t WHERE id > 0");
            assertThat(open.next()).isTrue();
            other.execute("DROP TABLE t").close();
            other.execute("CREATE TABLE t (name TEXT)").close();
            other.execute("INSERT INTO t VALUES ('x')").close();
            assertThat(text(open)).isEqualTo("2\n3\n");
            assertThat(text(session.execute("SELECT name FROM t"))).isEqualTo("x\n");
        }
    }

    @Test
    void closedSessionsAndDatabasesRefuseWork() {
        Database database = Mimir.open(dir);
        Session session = database.connect();
        Session closedSession = database.connect();
        closedSession.close();
        assertSqlState(() -> closedSession.execute("SELECT 1"), "08003");
        database.close();
        database.close();
        assertSqlState(() -> session.execute("SELECT 1"), "08003");
        assertSqlState(database::connect, "08003");
    }

    @Test
    void rejectsFilesThatAreNotDatabases() throws Exception {
        Files.write(dir.resolve("data.mimir"), new byte[8192]);
        assertSqlState(() -> Mimir.open(dir), "XX001");
    }

    @Test
    void detectsPagesChangedBehindItsBack() throws Exception {
        try (Database database = Mimir.open(dir);
                Session session = database.connect()) {
            session.execute("CREATE TABLE t (id INT)").close();
            session.execute("INSERT INTO t VALUES (1)").close();
        }
        Path file = dir.resolve("data.mimir");
        byte[] content = Files.readAllBytes(file);
        content[content.length - 1] ^= 1;
        Files.write(file, content);
        assertSqlState(
                () -> {
                    try (Database database = Mimir.open(dir);
                            Session session = database.connect()) {
                        text(session.execute("SELECT id FROM t"));
                        text(session.execute("EXPLAIN SELECT id FROM t WHERE id = 1"));
                        session.execute("VACUUM").close();
                    }
                },
                "XX001");
    }

    private static void assertSqlState(ThrowingCallable call, String state) {
        assertThatThrownBy(call).isInstanceOf(MimirException.class).hasFieldOrPropertyWithValue("sqlState", state);
    }
}
