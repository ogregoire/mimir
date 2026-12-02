package be.imgn.mimir.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLTransactionRollbackException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TransactionTest {

    @TempDir
    Path dir;

    private Connection connection;
    private Connection other;

    private String url() {
        return "jdbc:mimir:file:" + dir.resolve("db") + "?durability=relaxed";
    }

    @BeforeEach
    void connect() throws SQLException {
        connection = DriverManager.getConnection(url());
        other = DriverManager.getConnection(url());
        update(connection, "CREATE TABLE t (id INT PRIMARY KEY, v INT NOT NULL)");
        update(connection, "INSERT INTO t VALUES (1, 10), (2, 20)");
    }

    @AfterEach
    void disconnect() throws SQLException {
        connection.close();
        other.close();
    }

    private static int update(Connection on, String sql) throws SQLException {
        try (Statement statement = on.createStatement()) {
            return statement.executeUpdate(sql);
        }
    }

    private static List<String> rows(Connection on, String sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Statement statement = on.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                rows.add(result.getString(1));
            }
        }
        return rows;
    }

    @Test
    void workIsVisibleToOthersOnlyAfterCommit() throws SQLException {
        assertThat(connection.getAutoCommit()).isTrue();
        assertThatThrownBy(connection::commit).isInstanceOf(SQLException.class);
        assertThatThrownBy(connection::rollback).isInstanceOf(SQLException.class);
        connection.setAutoCommit(false);
        connection.commit();
        connection.rollback();
        update(connection, "UPDATE t SET v = 11 WHERE id = 1");
        update(connection, "INSERT INTO t VALUES (3, 30)");
        assertThat(rows(connection, "SELECT v FROM t ORDER BY id")).containsExactly("11", "20", "30");
        assertThat(rows(other, "SELECT v FROM t ORDER BY id")).containsExactly("10", "20");
        connection.commit();
        assertThat(rows(other, "SELECT v FROM t ORDER BY id")).containsExactly("11", "20", "30");

        update(connection, "DELETE FROM t");
        assertThat(rows(connection, "SELECT count(*) FROM t")).containsExactly("0");
        connection.rollback();
        assertThat(rows(connection, "SELECT count(*) FROM t")).containsExactly("3");

        update(connection, "UPDATE t SET v = 0 WHERE id = 3");
        connection.setAutoCommit(true);
        assertThat(rows(other, "SELECT v FROM t WHERE id = 3")).containsExactly("0");
        update(connection, "UPDATE t SET v = 1 WHERE id = 3");
        assertThat(rows(other, "SELECT v FROM t WHERE id = 3")).containsExactly("1");
    }

    @Test
    void closingRollsBackAndAFailedTransactionCannotCommit() throws SQLException {
        connection.setAutoCommit(false);
        update(connection, "UPDATE t SET v = 99");
        connection.close();
        assertThat(rows(other, "SELECT v FROM t ORDER BY id")).containsExactly("10", "20");

        other.setAutoCommit(false);
        update(other, "UPDATE t SET v = 12 WHERE id = 1");
        assertThatThrownBy(() -> update(other, "INSERT INTO t VALUES (1, 0)"))
                .hasFieldOrPropertyWithValue("SQLState", "23505");
        assertThatThrownBy(() -> rows(other, "SELECT 1")).hasFieldOrPropertyWithValue("SQLState", "25P02");
        assertThat(other.isValid(1)).isTrue();
        assertThatThrownBy(other::commit)
                .isInstanceOf(SQLTransactionRollbackException.class)
                .hasFieldOrPropertyWithValue("SQLState", "40000");
        assertThat(rows(other, "SELECT v FROM t ORDER BY id")).containsExactly("10", "20");
        other.rollback();

        update(other, "UPDATE t SET v = 13 WHERE id = 1");
        assertThatThrownBy(() -> update(other, "SELEC")).isInstanceOf(SQLException.class);
        assertThatThrownBy(() -> other.setAutoCommit(true)).hasFieldOrPropertyWithValue("SQLState", "40000");
        assertThat(other.getAutoCommit()).isFalse();
        assertThat(rows(other, "SELECT v FROM t ORDER BY id")).containsExactly("10", "20");
    }

    @Test
    void definitionsCommitTheOpenTransaction() throws SQLException {
        connection.setAutoCommit(false);
        update(connection, "UPDATE t SET v = 15 WHERE id = 1");
        update(connection, "CREATE TABLE u (x INT)");
        assertThat(rows(other, "SELECT v FROM t WHERE id = 1")).containsExactly("15");
        update(connection, "INSERT INTO u VALUES (1)");
        update(connection, "CREATE INDEX u_x ON u (x)");
        assertThat(rows(other, "SELECT x FROM u")).containsExactly("1");
        update(connection, "INSERT INTO u VALUES (2)");
        update(connection, "VACUUM");
        update(connection, "INSERT INTO u VALUES (3)");
        connection.rollback();
        assertThat(rows(connection, "SELECT x FROM u ORDER BY x")).containsExactly("1", "2");
        update(connection, "DROP TABLE u");
        connection.rollback();
        assertThatThrownBy(() -> rows(connection, "SELECT x FROM u")).hasFieldOrPropertyWithValue("SQLState", "42P01");
        connection.rollback();
        assertThat(connection.getMetaData().getConnection()).isSameAs(connection);
    }

    @Test
    void isolationLevelsAndSavepoints() throws SQLException {
        assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
        assertThatThrownBy(() -> connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE))
                .isInstanceOf(SQLFeatureNotSupportedException.class);
        connection.setAutoCommit(false);
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        assertThat(rows(connection, "SELECT v FROM t WHERE id = 1")).containsExactly("10");
        assertThatThrownBy(() -> connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED))
                .isInstanceOf(SQLException.class);
        update(other, "UPDATE t SET v = 77 WHERE id = 1");
        assertThat(rows(connection, "SELECT v FROM t WHERE id = 1")).containsExactly("10");
        assertThatThrownBy(() -> update(connection, "UPDATE t SET v = 78 WHERE id = 1"))
                .isInstanceOf(SQLTransactionRollbackException.class)
                .hasFieldOrPropertyWithValue("SQLState", "40001");
        connection.rollback();
        connection.setTransactionIsolation(Connection.TRANSACTION_READ_UNCOMMITTED);
        assertThat(rows(connection, "SELECT v FROM t WHERE id = 1")).containsExactly("77");
        update(other, "UPDATE t SET v = 79 WHERE id = 1");
        assertThat(rows(connection, "SELECT v FROM t WHERE id = 1")).containsExactly("79");
        connection.commit();

        update(connection, "INSERT INTO t VALUES (5, 50)");
        Savepoint first = connection.setSavepoint();
        update(connection, "INSERT INTO t VALUES (6, 60)");
        Savepoint named = connection.setSavepoint("My \"Point\"");
        assertThat(named.getSavepointName()).isEqualTo("My \"Point\"");
        update(connection, "INSERT INTO t VALUES (7, 70)");
        assertThatThrownBy(() -> update(connection, "INSERT INTO t VALUES (7, 71)"))
                .hasFieldOrPropertyWithValue("SQLState", "23505");
        connection.rollback(named);
        assertThat(rows(connection, "SELECT id FROM t WHERE id > 4 ORDER BY id"))
                .containsExactly("5", "6");
        connection.releaseSavepoint(named);
        connection.rollback(first);
        assertThatThrownBy(() -> connection.rollback(named)).hasFieldOrPropertyWithValue("SQLState", "3B001");
        connection.rollback(first);
        connection.commit();
        assertThat(rows(other, "SELECT id FROM t WHERE id > 4")).containsExactly("5");
        connection.setAutoCommit(true);
        assertThatThrownBy(connection::setSavepoint).isInstanceOf(SQLException.class);
    }

    @Test
    void transactionControlSentAsSqlKeepsTheConnectionInStep() throws SQLException {
        update(connection, "BEGIN");
        update(connection, "UPDATE t SET v = 1");
        assertThat(rows(other, "SELECT v FROM t ORDER BY id")).containsExactly("10", "20");
        update(connection, "  -- done\n COMMIT");
        assertThat(rows(other, "SELECT v FROM t ORDER BY id")).containsExactly("1", "1");

        connection.setAutoCommit(false);
        update(connection, "UPDATE t SET v = 2");
        update(connection, "SAVEPOINT s");
        update(connection, "UPDATE t SET v = 3");
        update(connection, "ROLLBACK TO SAVEPOINT s");
        update(connection, "/* end */ COMMIT");
        update(connection, "UPDATE t SET v = v + 1");
        update(connection, "ROLLBACK");
        update(connection, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ");
        assertThat(rows(connection, "SELECT v FROM t ORDER BY id")).containsExactly("2", "2");
        update(other, "UPDATE t SET v = 4");
        assertThat(rows(connection, "SELECT v FROM t ORDER BY id")).containsExactly("2", "2");
        connection.commit();
        assertThat(rows(connection, "SELECT v FROM t ORDER BY id")).containsExactly("4", "4");
    }

    @Test
    void aResultStreamsWhileItsConnectionWrites() throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO t VALUES (?, ?)")) {
            for (int i = 100; i < 3100; i++) {
                insert.setInt(1, i);
                insert.setInt(2, i);
                insert.addBatch();
            }
            assertThat(insert.executeBatch()).hasSize(3000);
        }
        connection.setAutoCommit(false);
        try (Statement query = connection.createStatement();
                ResultSet stream = query.executeQuery("SELECT id, v FROM t WHERE id >= 100");
                PreparedStatement write = connection.prepareStatement("UPDATE t SET v = v + 1 WHERE id = ?")) {
            int seen = 0;
            while (stream.next()) {
                assertThat(stream.getInt(2)).isEqualTo(stream.getInt(1));
                write.setInt(1, stream.getInt(1));
                assertThat(write.executeUpdate()).isEqualTo(1);
                seen++;
                if (seen == 1500) {
                    connection.commit();
                }
            }
            assertThat(seen).isEqualTo(3000);
            connection.commit();
            ResultSet doomed = query.executeQuery("SELECT id FROM t");
            assertThat(doomed.next()).isTrue();
            connection.rollback();
            assertThatThrownBy(doomed::next).hasFieldOrPropertyWithValue("SQLState", "24000");
        }
        assertThat(rows(other, "SELECT count(*) FROM t WHERE v = id + 1")).containsExactly("3000");
    }

    @Test
    void connectionsOnManyThreadsDoNotLoseUpdates() throws Exception {
        int threads = 8;
        int rounds = 100;
        update(connection, "CREATE TABLE counter (id INT PRIMARY KEY, n INT)");
        update(connection, "INSERT INTO counter VALUES (1, 0)");
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Integer>> done = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                done.add(pool.submit(() -> increment(rounds)));
            }
            for (Future<Integer> future : done) {
                assertThat(future.get(120, TimeUnit.SECONDS)).isEqualTo(rounds);
            }
        }
        assertThat(rows(connection, "SELECT n FROM counter")).containsExactly(Integer.toString(threads * rounds));
    }

    private int increment(int rounds) throws SQLException {
        int updated = 0;
        try (Connection own = DriverManager.getConnection(url());
                PreparedStatement add = own.prepareStatement("UPDATE counter SET n = n + ? WHERE id = 1")) {
            own.setAutoCommit(false);
            for (int i = 0; i < rounds; i++) {
                add.setInt(1, 1);
                updated += add.executeUpdate();
                own.commit();
            }
        }
        return updated;
    }
}
