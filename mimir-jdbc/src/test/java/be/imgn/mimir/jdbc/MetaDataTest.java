package be.imgn.mimir.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MetaDataTest {

    @TempDir
    Path dir;

    private static List<String> rows(ResultSet result, String... columns) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (result) {
            while (result.next()) {
                StringBuilder row = new StringBuilder();
                for (String column : columns) {
                    row.append(row.isEmpty() ? "" : "|").append(result.getString(column));
                }
                rows.add(row.toString());
            }
        }
        return rows;
    }

    @Test
    void describesTheDatabaseAndItsSchema() throws SQLException {
        String url = "jdbc:mimir:file:" + dir.resolve("db");
        try (Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE person (id BIGSERIAL PRIMARY KEY, name VARCHAR(40) NOT NULL,"
                    + " email TEXT UNIQUE, balance NUMERIC(10, 2) DEFAULT 0, born DATE)");
            statement.execute("CREATE TABLE edge (a INT, b INT, w REAL, PRIMARY KEY (b, a))");
            statement.execute("CREATE INDEX person_born ON person (born DESC, name)");
            DatabaseMetaData meta = connection.getMetaData();

            assertThat(meta.getDatabaseProductName()).isEqualTo("Mimir");
            assertThat(meta.getURL()).isEqualTo(url);
            assertThat(meta.getJDBCMajorVersion()).isEqualTo(4);
            assertThat(meta.getIdentifierQuoteString()).isEqualTo("\"");
            assertThat(meta.supportsTransactions()).isTrue();
            assertThat(meta.supportsSavepoints()).isTrue();
            assertThat(meta.dataDefinitionCausesTransactionCommit()).isTrue();
            assertThat(meta.supportsStoredProcedures()).isFalse();
            assertThat(meta.supportsTransactionIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ))
                    .isTrue();
            assertThat(meta.supportsTransactionIsolationLevel(Connection.TRANSACTION_SERIALIZABLE))
                    .isFalse();
            assertThat(meta.supportsResultSetType(ResultSet.TYPE_FORWARD_ONLY)).isTrue();
            assertThat(meta.unwrap(DatabaseMetaData.class)).isSameAs(meta);

            assertThat(rows(meta.getCatalogs(), "TABLE_CAT")).containsExactly("mimir");
            assertThat(rows(meta.getSchemas(), "TABLE_SCHEM", "TABLE_CATALOG")).containsExactly("public|mimir");
            assertThat(rows(meta.getSchemas(null, "pri%"), "TABLE_SCHEM")).isEmpty();
            assertThat(rows(meta.getTableTypes(), "TABLE_TYPE")).containsExactly("TABLE");
            assertThat(rows(
                            meta.getTables(null, null, "%", null),
                            "TABLE_CAT",
                            "TABLE_SCHEM",
                            "TABLE_NAME",
                            "TABLE_TYPE"))
                    .containsExactly("mimir|public|edge|TABLE", "mimir|public|person|TABLE");
            assertThat(rows(meta.getTables("mimir", "public", "per%", new String[] {"TABLE", "VIEW"}), "TABLE_NAME"))
                    .containsExactly("person");
            assertThat(rows(meta.getTables(null, null, null, new String[] {"VIEW"}), "TABLE_NAME"))
                    .isEmpty();
            assertThat(rows(meta.getTables("other", null, null, null), "TABLE_NAME"))
                    .isEmpty();

            assertThat(rows(
                            meta.getColumns(null, null, "person", null),
                            "COLUMN_NAME",
                            "DATA_TYPE",
                            "TYPE_NAME",
                            "COLUMN_SIZE",
                            "DECIMAL_DIGITS",
                            "NULLABLE",
                            "COLUMN_DEF",
                            "ORDINAL_POSITION",
                            "IS_NULLABLE",
                            "IS_AUTOINCREMENT"))
                    .containsExactly(
                            "id|" + Types.BIGINT + "|bigint|19|0|0|null|1|NO|YES",
                            "name|" + Types.VARCHAR + "|varchar|40|0|0|null|2|NO|NO",
                            "email|" + Types.VARCHAR + "|text|" + Integer.MAX_VALUE + "|0|1|null|3|YES|NO",
                            "balance|" + Types.NUMERIC + "|numeric|10|2|1|0|4|YES|NO",
                            "born|" + Types.DATE + "|date|10|0|1|null|5|YES|NO");
            assertThat(rows(meta.getColumns(null, "public", "%", "b%"), "TABLE_NAME", "COLUMN_NAME"))
                    .containsExactly("edge|b", "person|balance", "person|born");
            try (ResultSet column = meta.getColumns(null, null, "edge", "w")) {
                assertThat(column.next()).isTrue();
                assertThat(column.getInt("DATA_TYPE")).isEqualTo(Types.REAL);
                assertThat(column.getInt("NULLABLE")).isEqualTo(DatabaseMetaData.columnNullable);
            }

            assertThat(rows(meta.getPrimaryKeys(null, null, "edge"), "COLUMN_NAME", "KEY_SEQ", "PK_NAME"))
                    .containsExactly("a|2|edge_pkey", "b|1|edge_pkey");
            assertThat(rows(meta.getPrimaryKeys("mimir", "public", "person"), "TABLE_NAME", "COLUMN_NAME"))
                    .containsExactly("person|id");
            assertThat(rows(
                            meta.getIndexInfo(null, null, "person", false, true),
                            "INDEX_NAME",
                            "NON_UNIQUE",
                            "ORDINAL_POSITION",
                            "COLUMN_NAME",
                            "ASC_OR_DESC"))
                    .containsExactly(
                            "person_email_key|false|1|email|A",
                            "person_pkey|false|1|id|A",
                            "person_born|true|1|born|D",
                            "person_born|true|2|name|A");
            assertThat(rows(meta.getIndexInfo(null, null, "person", true, true), "INDEX_NAME"))
                    .containsExactly("person_email_key", "person_pkey");

            List<String> types = rows(meta.getTypeInfo(), "TYPE_NAME", "DATA_TYPE");
            assertThat(types).contains("integer|" + Types.INTEGER, "varchar|" + Types.VARCHAR, "uuid|" + Types.OTHER);
            assertThat(types).hasSize(15);
            try (ResultSet none = meta.getImportedKeys(null, null, "person")) {
                assertThat(none.getMetaData().getColumnCount()).isEqualTo(14);
                assertThat(none.getMetaData().getColumnLabel(4)).isEqualTo("PKCOLUMN_NAME");
                assertThat(none.next()).isFalse();
            }
            assertThat(rows(meta.getProcedures(null, null, null), "PROCEDURE_NAME"))
                    .isEmpty();
            assertThat(rows(meta.getTablePrivileges(null, null, null), "GRANTEE"))
                    .isEmpty();
        }
    }

    @Test
    void describesForeignKeys() throws SQLException {
        String url = "jdbc:mimir:file:" + dir.resolve("keys");
        try (Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE person (id BIGSERIAL PRIMARY KEY, name TEXT)");
            statement.execute("CREATE TABLE edge (a INT, b INT, PRIMARY KEY (b, a))");
            statement.execute("CREATE TABLE visit (id INT PRIMARY KEY, who BIGINT REFERENCES person ON DELETE CASCADE,"
                    + " x INT, y INT, CONSTRAINT visit_place FOREIGN KEY (x, y) REFERENCES edge (a, b)"
                    + " ON UPDATE SET NULL ON DELETE RESTRICT)");
            DatabaseMetaData meta = connection.getMetaData();
            String[] key = {
                "PKTABLE_NAME",
                "PKCOLUMN_NAME",
                "FKTABLE_NAME",
                "FKCOLUMN_NAME",
                "KEY_SEQ",
                "UPDATE_RULE",
                "DELETE_RULE",
                "FK_NAME",
                "PK_NAME",
                "DEFERRABILITY"
            };
            String who = "person|id|visit|who|1|" + DatabaseMetaData.importedKeyNoAction + "|"
                    + DatabaseMetaData.importedKeyCascade + "|visit_who_fkey|person_pkey|"
                    + DatabaseMetaData.importedKeyNotDeferrable;
            String place = "|" + DatabaseMetaData.importedKeySetNull + "|" + DatabaseMetaData.importedKeyRestrict
                    + "|visit_place|edge_pkey|" + DatabaseMetaData.importedKeyNotDeferrable;
            assertThat(rows(meta.getImportedKeys(null, null, "visit"), key))
                    .containsExactly("edge|b|visit|y|1" + place, "edge|a|visit|x|2" + place, who);
            assertThat(rows(meta.getExportedKeys("mimir", "public", "person"), key))
                    .containsExactly(who);
            assertThat(rows(meta.getCrossReference(null, null, "edge", null, null, "visit"), key))
                    .hasSize(2);
            assertThat(rows(meta.getCrossReference(null, null, "person", null, null, "edge"), key))
                    .isEmpty();
            assertThat(rows(meta.getImportedKeys(null, "elsewhere", "visit"), key))
                    .isEmpty();
            assertThat(meta.supportsIntegrityEnhancementFacility()).isTrue();
            assertThatThrownBy(() -> statement.execute("INSERT INTO visit VALUES (1, 7, NULL, NULL)"))
                    .isInstanceOf(SQLIntegrityConstraintViolationException.class)
                    .hasFieldOrPropertyWithValue("SQLState", "23503");
        }
    }
}
