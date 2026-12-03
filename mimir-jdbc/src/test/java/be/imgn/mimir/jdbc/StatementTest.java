package be.imgn.mimir.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLSyntaxErrorException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StatementTest {

    @TempDir
    Path dir;

    private Connection connection;

    @BeforeEach
    void connect() throws SQLException {
        connection = DriverManager.getConnection("jdbc:mimir:file:" + dir.resolve("db") + "?durability=relaxed");
    }

    @AfterEach
    void disconnect() throws SQLException {
        connection.close();
    }

    private void run(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<String> rows(String sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                StringBuilder row = new StringBuilder();
                for (int i = 1; i <= columns; i++) {
                    row.append(i == 1 ? "" : "|").append(result.getString(i));
                }
                rows.add(row.toString());
            }
        }
        return rows;
    }

    @Test
    void statementsReportResultSetsAndUpdateCounts() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            assertThat(statement.execute("CREATE TABLE t (id INT PRIMARY KEY, name TEXT)"))
                    .isFalse();
            assertThat(statement.getUpdateCount()).isZero();
            assertThat(statement.executeUpdate("INSERT INTO t VALUES (1, 'a'), (2, 'b'), (3, 'c')"))
                    .isEqualTo(3);
            assertThat(statement.executeLargeUpdate("UPDATE t SET name = 'z' WHERE id > 1"))
                    .isEqualTo(2);
            assertThat(statement.execute("SELECT id, name FROM t ORDER BY id")).isTrue();
            assertThat(statement.getUpdateCount()).isEqualTo(-1);
            ResultSet first = statement.getResultSet();
            assertThat(first.next()).isTrue();
            assertThat(first.getInt("ID")).isEqualTo(1);
            assertThat(first.getString("name")).isEqualTo("a");
            assertThat(first.getRow()).isEqualTo(1);
            assertThat(first.isFirst()).isTrue();
            assertThat(statement.getMoreResults()).isFalse();
            assertThat(first.isClosed()).isTrue();
            assertThat(statement.getUpdateCount()).isEqualTo(-1);

            assertThat(statement.execute("DELETE FROM t WHERE id = 3 RETURNING name"))
                    .isTrue();
            ResultSet returned = statement.getResultSet();
            assertThat(returned.next()).isTrue();
            assertThat(returned.getString(1)).isEqualTo("z");
            ResultSet next = statement.executeQuery("SELECT count(*) FROM t");
            assertThat(returned.isClosed()).isTrue();
            assertThat(next.next()).isTrue();
            assertThat(next.getLong(1)).isEqualTo(2);
            assertThat(next.next()).isFalse();
            assertThat(next.isAfterLast()).isTrue();

            assertThatThrownBy(() -> statement.executeQuery("UPDATE t SET name = 'q'"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("did not return a result set");
            assertThatThrownBy(() -> statement.executeUpdate("SELECT 1"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("returned a result set");
            statement.setMaxRows(1);
            assertThat(rowCount(statement.executeQuery("SELECT id FROM t"))).isEqualTo(1);
            statement.setMaxRows(0);
            statement.setQueryTimeout(30);
            statement.setFetchSize(100);
            assertThat(statement.getQueryTimeout()).isEqualTo(30);
            assertThat(rowCount(statement.executeQuery("SELECT id FROM t"))).isEqualTo(2);
        }
        Statement closing = connection.createStatement();
        ResultSet open = closing.executeQuery("SELECT 1");
        closing.close();
        closing.close();
        assertThat(closing.isClosed()).isTrue();
        assertThat(open.isClosed()).isTrue();
        assertThatThrownBy(() -> closing.execute("SELECT 1")).hasFieldOrPropertyWithValue("SQLState", "08003");
        assertThatThrownBy(open::next).hasFieldOrPropertyWithValue("SQLState", "24000");
        assertThat(rows("SELECT id, name FROM t ORDER BY id")).containsExactly("1|q", "2|q");
    }

    private static int rowCount(ResultSet result) throws SQLException {
        int count = 0;
        while (result.next()) {
            count++;
        }
        return count;
    }

    @Test
    void failuresHaveTheExceptionClassOfTheirSqlState() throws SQLException {
        run("CREATE TABLE t (id INT PRIMARY KEY, n INT NOT NULL)");
        run("INSERT INTO t VALUES (1, 1)");
        assertThatThrownBy(() -> run("INSERT INTO t VALUES (1, 2)"))
                .isInstanceOf(SQLIntegrityConstraintViolationException.class)
                .hasFieldOrPropertyWithValue("SQLState", "23505");
        assertThatThrownBy(() -> run("INSERT INTO t VALUES (2, NULL)"))
                .isInstanceOf(SQLIntegrityConstraintViolationException.class);
        assertThatThrownBy(() -> run("SELEC 1")).isInstanceOf(SQLSyntaxErrorException.class);
        assertThatThrownBy(() -> run("SELECT nope FROM t"))
                .isInstanceOf(SQLSyntaxErrorException.class)
                .hasFieldOrPropertyWithValue("SQLState", "42703");
        assertThatThrownBy(() -> rows("SELECT 1 / (n - 1) FROM t"))
                .isInstanceOf(SQLDataException.class)
                .hasFieldOrPropertyWithValue("SQLState", "22012");
        assertThatThrownBy(() -> run("CREATE TABLE u (a INT REFERENCES t (id) DEFERRABLE)"))
                .isInstanceOf(SQLFeatureNotSupportedException.class);
        assertThatThrownBy(() -> connection.prepareCall("{call f()}"))
                .isInstanceOf(SQLFeatureNotSupportedException.class);
        assertThatThrownBy(
                        () -> connection.createStatement(ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY))
                .isInstanceOf(SQLFeatureNotSupportedException.class);
        assertThat(rows("SELECT n FROM t")).containsExactly("1");
    }

    @Test
    void everyTypeTravelsBothWays() throws SQLException {
        run("CREATE TABLE v (id INT PRIMARY KEY, b BOOLEAN, s SMALLINT, i INTEGER, l BIGINT, r REAL,"
                + " d DOUBLE PRECISION, n NUMERIC(12, 3), t TEXT, c VARCHAR(10), x BYTEA, dt DATE, tm TIME,"
                + " ts TIMESTAMP, tz TIMESTAMPTZ, u UUID)");
        UUID uuid = UUID.randomUUID();
        LocalDateTime moment = LocalDateTime.of(2026, 12, 2, 13, 14, 15, 123_000_000);
        Instant instant = moment.toInstant(ZoneOffset.ofHours(3));
        try (PreparedStatement insert =
                connection.prepareStatement("INSERT INTO v VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setInt(1, 1);
            insert.setBoolean(2, true);
            insert.setShort(3, (short) -7);
            insert.setInt(4, 123_456);
            insert.setLong(5, 1L << 40);
            insert.setFloat(6, 0.1f);
            insert.setDouble(7, 2.5);
            insert.setBigDecimal(8, new BigDecimal("1234.5"));
            insert.setString(9, "héllo");
            insert.setString(10, "short");
            insert.setBytes(11, new byte[] {1, 2, 3});
            insert.setDate(12, Date.valueOf("2026-12-02"));
            insert.setTime(13, Time.valueOf("13:14:15"));
            insert.setTimestamp(14, Timestamp.valueOf(moment));
            insert.setTimestamp(15, Timestamp.from(instant));
            insert.setObject(16, uuid);
            assertThat(insert.executeUpdate()).isEqualTo(1);
            insert.setInt(1, 2);
            for (int i = 2; i <= 16; i++) {
                insert.setNull(i, Types.NULL);
            }
            insert.setObject(12, LocalDate.of(2026, 1, 1));
            insert.setObject(13, LocalTime.of(1, 2, 3));
            insert.setObject(14, moment);
            insert.setObject(15, OffsetDateTime.ofInstant(instant, ZoneOffset.ofHours(-5)));
            assertThat(insert.executeUpdate()).isEqualTo(1);
            assertThat(insert.getParameterMetaData().getParameterCount()).isEqualTo(16);
        }
        try (Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT * FROM v ORDER BY id")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getBoolean("b")).isTrue();
            assertThat(row.getShort("s")).isEqualTo((short) -7);
            assertThat(row.getInt("i")).isEqualTo(123_456);
            assertThat(row.getLong("l")).isEqualTo(1L << 40);
            assertThat(row.getFloat("r")).isEqualTo(0.1f);
            assertThat(row.getString("r")).isEqualTo("0.1");
            assertThat(row.getDouble("d")).isEqualTo(2.5);
            assertThat(row.getBigDecimal("n")).isEqualTo(new BigDecimal("1234.500"));
            assertThat(row.getString("t")).isEqualTo("héllo");
            assertThat(row.getBytes("x")).containsExactly(1, 2, 3);
            assertThat(row.getDate("dt")).isEqualTo(Date.valueOf("2026-12-02"));
            assertThat(row.getTime("tm")).isEqualTo(Time.valueOf("13:14:15"));
            assertThat(row.getTimestamp("ts")).isEqualTo(Timestamp.valueOf(moment));
            assertThat(row.getTimestamp("tz").toInstant()).isEqualTo(instant);
            assertThat(row.getObject("u")).isEqualTo(uuid);
            assertThat(row.getObject("s")).isEqualTo(-7);
            assertThat(row.getObject("i")).isEqualTo(123_456);
            assertThat(row.getObject("l")).isEqualTo(1L << 40);
            assertThat(row.getObject("r")).isEqualTo(0.1f);
            assertThat(row.getObject("ts")).isEqualTo(Timestamp.valueOf(moment));
            assertThat(row.getObject("tz")).isEqualTo(instant.atOffset(ZoneOffset.UTC));
            assertThat(row.getObject("dt", LocalDate.class)).isEqualTo(LocalDate.of(2026, 12, 2));
            assertThat(row.getObject("ts", LocalDateTime.class)).isEqualTo(moment);
            assertThat(row.getObject("tz", Instant.class)).isEqualTo(instant);
            assertThat(row.getObject("i", Long.class)).isEqualTo(123_456L);
            assertThat(row.getInt("n")).isEqualTo(1234);
            assertThat(row.wasNull()).isFalse();
            assertThatThrownBy(() -> row.getByte("i")).hasFieldOrPropertyWithValue("SQLState", "22003");
            assertThatThrownBy(() -> row.getInt("l")).hasFieldOrPropertyWithValue("SQLState", "22003");
            assertThatThrownBy(() -> row.getInt("nope")).hasFieldOrPropertyWithValue("SQLState", "42703");
            assertThatThrownBy(() -> row.getInt(99)).hasFieldOrPropertyWithValue("SQLState", "42703");

            ResultSetMetaData meta = row.getMetaData();
            assertThat(meta.getColumnCount()).isEqualTo(16);
            assertThat(meta.getColumnLabel(1)).isEqualTo("id");
            assertThat(meta.getColumnType(4)).isEqualTo(Types.INTEGER);
            assertThat(meta.getColumnType(8)).isEqualTo(Types.NUMERIC);
            assertThat(meta.getPrecision(8)).isEqualTo(12);
            assertThat(meta.getScale(8)).isEqualTo(3);
            assertThat(meta.getColumnTypeName(10)).isEqualTo("varchar");
            assertThat(meta.getPrecision(10)).isEqualTo(10);
            assertThat(meta.getColumnTypeName(9)).isEqualTo("text");
            assertThat(meta.getPrecision(9)).isPositive();
            assertThat(meta.getColumnClassName(15)).isEqualTo(OffsetDateTime.class.getName());
            assertThat(meta.getColumnType(16)).isEqualTo(Types.OTHER);
            assertThat(meta.isSigned(5)).isTrue();

            assertThat(row.next()).isTrue();
            assertThat(row.getInt("i")).isZero();
            assertThat(row.wasNull()).isTrue();
            assertThat(row.getString("t")).isNull();
            assertThat(row.getObject("u")).isNull();
            assertThat(row.getBoolean("b")).isFalse();
            assertThat(row.getObject("dt", LocalDate.class)).isEqualTo(LocalDate.of(2026, 1, 1));
            assertThat(row.getObject("tm", LocalTime.class)).isEqualTo(LocalTime.of(1, 2, 3));
            assertThat(row.getObject("ts", LocalDateTime.class)).isEqualTo(moment);
            assertThat(row.getObject("tz", Instant.class)).isEqualTo(instant);
            assertThat(row.next()).isFalse();
        }
    }

    @Test
    void preparedStatementsBindBatchAndReturnKeys() throws SQLException {
        run("CREATE TABLE item (id BIGSERIAL PRIMARY KEY, name TEXT NOT NULL UNIQUE, qty INT DEFAULT 1)");
        try (PreparedStatement insert =
                connection.prepareStatement("INSERT INTO item (name) VALUES (?)", Statement.RETURN_GENERATED_KEYS)) {
            assertThatThrownBy(insert::executeUpdate).hasFieldOrPropertyWithValue("SQLState", "07001");
            assertThatThrownBy(() -> insert.setString(2, "x")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> insert.execute("SELECT 1")).isInstanceOf(SQLException.class);
            insert.setString(1, "nut");
            assertThat(insert.executeUpdate()).isEqualTo(1);
            try (ResultSet keys = insert.getGeneratedKeys()) {
                assertThat(keys.getMetaData().getColumnCount()).isEqualTo(1);
                assertThat(keys.next()).isTrue();
                assertThat(keys.getLong(1)).isEqualTo(1);
                assertThat(keys.getLong("id")).isEqualTo(1);
                assertThat(keys.next()).isFalse();
            }
            insert.clearParameters();
            assertThatThrownBy(insert::executeUpdate).hasFieldOrPropertyWithValue("SQLState", "07001");
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO item (name, qty) VALUES (?, ?), (?, ?)", new String[] {"QTY", "id"})) {
            insert.setString(1, "bolt");
            insert.setInt(2, 5);
            insert.setObject(3, "gear");
            insert.setObject(4, 6L);
            assertThat(insert.execute()).isFalse();
            assertThat(insert.getUpdateCount()).isEqualTo(2);
            try (ResultSet keys = insert.getGeneratedKeys()) {
                assertThat(keys.next()).isTrue();
                assertThat(keys.getInt("qty")).isEqualTo(5);
                assertThat(keys.getLong("id")).isEqualTo(2);
                assertThat(keys.next()).isTrue();
                assertThat(keys.getLong(2)).isEqualTo(3);
            }
        }
        try (Statement statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(
                            "INSERT INTO item (name) VALUES ('cog')", Statement.RETURN_GENERATED_KEYS))
                    .isEqualTo(1);
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertThat(keys.next()).isTrue();
                assertThat(keys.getLong(1)).isEqualTo(4);
            }
            statement.executeUpdate("UPDATE item SET qty = 9 WHERE id = 4", Statement.RETURN_GENERATED_KEYS);
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertThat(keys.next()).isFalse();
            }
            statement.executeUpdate("DELETE FROM item WHERE id = 4");
            try (ResultSet keys = statement.getGeneratedKeys()) {
                assertThat(keys.next()).isFalse();
            }
            statement.addBatch("UPDATE item SET qty = qty + 1");
            statement.addBatch("DELETE FROM item WHERE name = 'nope'");
            assertThat(statement.executeBatch()).containsExactly(3, 0);
            assertThat(statement.executeBatch()).isEmpty();
        }
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO item (name, qty) VALUES (?, ?)")) {
            for (String name : List.of("a", "b", "nut", "c")) {
                insert.setString(1, name);
                insert.setInt(2, 0);
                insert.addBatch();
            }
            assertThatThrownBy(insert::executeBatch).isInstanceOfSatisfying(BatchUpdateException.class, failure -> {
                assertThat(failure.getUpdateCounts()).containsExactly(1, 1);
                assertThat(failure.getSQLState()).isEqualTo("23505");
            });
            insert.setString(1, "d");
            insert.setInt(2, 0);
            insert.addBatch();
            assertThat(insert.executeLargeBatch()).containsExactly(1L);
        }
        try (PreparedStatement query =
                connection.prepareStatement("SELECT name FROM item WHERE qty = ? ORDER BY name")) {
            assertThat(query.getMetaData()).isNull();
            query.setInt(1, 0);
            try (ResultSet found = query.executeQuery()) {
                assertThat(query.getMetaData().getColumnLabel(1)).isEqualTo("name");
                List<String> names = new ArrayList<>();
                while (found.next()) {
                    names.add(found.getString(1));
                }
                assertThat(names).containsExactly("a", "b", "d");
            }
        }
    }

    @Test
    void aStatementIsCancelledOrTimesOut() throws Exception {
        run("CREATE TABLE n (i INT PRIMARY KEY)");
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO n VALUES (?)")) {
            for (int i = 0; i < 120; i++) {
                insert.setInt(1, i);
                insert.addBatch();
            }
            insert.executeBatch();
        }
        String many = "SELECT count(*) FROM n a, n b, n c, n d";
        try (Statement statement = connection.createStatement();
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            statement.setQueryTimeout(1);
            assertThat(statement.getQueryTimeout()).isEqualTo(1);
            assertThatThrownBy(() -> statement.executeQuery(many))
                    .isInstanceOf(SQLTimeoutException.class)
                    .hasFieldOrPropertyWithValue("SQLState", "57014");
            assertThatThrownBy(() -> statement.setQueryTimeout(-1)).isInstanceOf(SQLException.class);

            statement.setQueryTimeout(0);
            statement.cancel();
            Future<SQLException> running = pool.submit(() -> {
                try (ResultSet rows = statement.executeQuery(many)) {
                    return rows.next() ? null : new SQLException("no row");
                } catch (SQLException e) {
                    return e;
                }
            });
            assertThatThrownBy(() -> running.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            statement.cancel();
            SQLException cancelled = running.get(60, TimeUnit.SECONDS);
            assertThat(cancelled instanceof SQLTimeoutException).isFalse();
            assertThat(cancelled.getSQLState()).isEqualTo("57014");
            assertThat(rows("SELECT count(*) FROM n")).containsExactly("120");
        }
    }

    @Test
    void theUrlSetsTheTimeoutsOfItsConnection() throws SQLException {
        run("CREATE TABLE t (id INT PRIMARY KEY, v INT)");
        run("INSERT INTO t VALUES (1, 0)");
        String url =
                "jdbc:mimir:file:" + dir.resolve("db") + "?durability=relaxed&lockTimeout=150&statementTimeout=60000";
        try (Connection other = DriverManager.getConnection(url);
                Statement theirs = other.createStatement();
                Statement mine = connection.createStatement();
                ResultSet shown = theirs.executeQuery("SHOW lock_timeout")) {
            assertThat(shown.next()).isTrue();
            assertThat(shown.getString(1)).isEqualTo("150ms");
            connection.setAutoCommit(false);
            mine.executeUpdate("UPDATE t SET v = 1 WHERE id = 1");
            assertThatThrownBy(() -> theirs.executeUpdate("UPDATE t SET v = 2 WHERE id = 1"))
                    .hasFieldOrPropertyWithValue("SQLState", "55P03");
            connection.rollback();
            connection.setAutoCommit(true);
            theirs.execute("SET statement_timeout = 0");
            assertThat(theirs.executeUpdate("UPDATE t SET v = 2 WHERE id = 1")).isEqualTo(1);
        }
        assertThatThrownBy(
                        () -> DriverManager.getConnection("jdbc:mimir:file:" + dir.resolve("db") + "?lockTimeout=soon"))
                .isInstanceOf(SQLException.class);
    }
}
