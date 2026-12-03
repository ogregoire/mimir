package be.imgn.mimir.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.Database;
import be.imgn.mimir.Mimir;
import be.imgn.mimir.MimirException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.Statement;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MimirDriverTest {

    @TempDir
    Path dir;

    private String url() {
        return "jdbc:mimir:file:" + dir.resolve("db");
    }

    private static long count(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            assertThat(rows.next()).isTrue();
            return rows.getLong(1);
        }
    }

    @Test
    void isDiscoveredByDriverManager() throws SQLException {
        assertThat(DriverManager.getDriver("jdbc:mimir:file:/tmp/db")).isInstanceOf(MimirDriver.class);
        assertThat(new MimirDriver().connect("jdbc:postgresql://localhost/db", null))
                .isNull();
        assertThat(new MimirDriver().getPropertyInfo(url(), null))
                .extracting(info -> info.name)
                .containsExactly("durability", "lockTimeout", "statementTimeout");
    }

    @Test
    void refusesUrlsItCannotServe() {
        assertThatThrownBy(() -> DriverManager.getConnection("jdbc:mimir:mem:test"))
                .isInstanceOf(SQLFeatureNotSupportedException.class)
                .hasFieldOrPropertyWithValue("SQLState", "0A000");
        assertThatThrownBy(() -> DriverManager.getConnection("jdbc:mimir://localhost/db"))
                .isInstanceOf(SQLFeatureNotSupportedException.class);
        assertThatThrownBy(() -> DriverManager.getConnection("jdbc:mimir:nonsense"))
                .isInstanceOf(SQLNonTransientConnectionException.class)
                .hasFieldOrPropertyWithValue("SQLState", "08001");
        assertThatThrownBy(() -> DriverManager.getConnection("jdbc:mimir:file:"))
                .hasFieldOrPropertyWithValue("SQLState", "08001");
        assertThatThrownBy(() -> DriverManager.getConnection(url() + "?durability=never"))
                .hasFieldOrPropertyWithValue("SQLState", "08001");
        assertThatThrownBy(() -> DriverManager.getConnection(url() + "?color=blue"))
                .hasFieldOrPropertyWithValue("SQLState", "08001");
    }

    @Test
    void connectionsToOneDirectoryShareTheDatabase() throws SQLException {
        try (Connection first = DriverManager.getConnection(url());
                Connection second = DriverManager.getConnection(url())) {
            try (Statement statement = first.createStatement()) {
                statement.execute("CREATE TABLE t (id INT PRIMARY KEY)");
                assertThat(statement.executeUpdate("INSERT INTO t VALUES (1), (2)"))
                        .isEqualTo(2);
            }
            assertThat(count(second, "t")).isEqualTo(2);
            assertThat(first.isValid(1)).isTrue();
            assertThat(first.getMetaData().getConnection()).isSameAs(first);
            assertThatThrownBy(() -> DriverManager.getConnection(url() + "?durability=relaxed"))
                    .isInstanceOf(SQLNonTransientConnectionException.class)
                    .hasMessageContaining("already open");
            assertThatThrownBy(() -> Mimir.open(dir.resolve("db")))
                    .isInstanceOfSatisfying(
                            MimirException.class, e -> assertThat(e.sqlState()).isEqualTo("55006"));
        }
        Properties relaxed = new Properties();
        relaxed.setProperty("durability", "RELAXED");
        Connection reopened = DriverManager.getConnection(url(), relaxed);
        assertThat(count(reopened, "t")).isEqualTo(2);
        reopened.close();
        reopened.close();
        assertThat(reopened.isClosed()).isTrue();
        assertThat(reopened.isValid(1)).isFalse();
        assertThatThrownBy(reopened::createStatement).hasFieldOrPropertyWithValue("SQLState", "08003");
        try (Database database = Mimir.open(dir.resolve("db"))) {
            assertThat(database).isNotNull();
        }
    }

    @Test
    void aDataSourceServesAUrlOrAnOpenDatabase() throws SQLException {
        MimirDataSource byUrl = new MimirDataSource(url() + "?durability=relaxed");
        try (Connection connection = byUrl.getConnection()) {
            connection.createStatement().execute("CREATE TABLE t (id INT)");
            assertThat(byUrl.isWrapperFor(MimirDataSource.class)).isTrue();
            assertThat(byUrl.unwrap(MimirDataSource.class)).isSameAs(byUrl);
        }
        try (Database database = Mimir.open(dir.resolve("db"))) {
            MimirDataSource embedded = new MimirDataSource(database);
            try (Connection one = embedded.getConnection();
                    Connection two = embedded.getConnection("user", "password")) {
                one.createStatement().executeUpdate("INSERT INTO t VALUES (7)");
                assertThat(count(two, "t")).isEqualTo(1);
            }
            try (Connection later = embedded.getConnection()) {
                assertThat(count(later, "t")).isEqualTo(1);
            }
        }
        assertThatThrownBy(() -> new MimirDataSource("jdbc:other:x").getConnection())
                .isInstanceOf(SQLException.class);
    }
}
