package be.imgn.mimir.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import org.junit.jupiter.api.Test;

class MimirDriverTest {

    @Test
    void isDiscoveredByDriverManager() throws SQLException {
        assertThat(DriverManager.getDriver("jdbc:mimir:file:/tmp/db")).isInstanceOf(MimirDriver.class);
    }

    @Test
    void ignoresForeignUrls() throws SQLException {
        assertThat(new MimirDriver().connect("jdbc:postgresql://localhost/db", null))
                .isNull();
    }

    @Test
    void reportsUnsupportedConnectionsWithSqlState() {
        assertThatThrownBy(() -> DriverManager.getConnection("jdbc:mimir:file:/tmp/db"))
                .isInstanceOf(SQLFeatureNotSupportedException.class)
                .hasFieldOrPropertyWithValue("SQLState", "0A000");
    }
}
