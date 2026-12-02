package be.imgn.mimir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
            assertSqlState(() -> session.execute("BEGIN"), "0A000");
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

    private static void assertSqlState(ThrowingCallable call, String state) {
        assertThatThrownBy(call).isInstanceOf(MimirException.class).hasFieldOrPropertyWithValue("sqlState", state);
    }
}
