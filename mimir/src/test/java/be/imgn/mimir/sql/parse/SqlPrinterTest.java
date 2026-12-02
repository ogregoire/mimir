package be.imgn.mimir.sql.parse;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.SqlPrinter;
import be.imgn.mimir.sql.ast.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;

class SqlPrinterTest {

    private static Expr expr(String sql) {
        Statement.CreateTable table =
                (Statement.CreateTable) SqlParser.parse("CREATE TABLE t (a INT CHECK (" + sql + "))");
        return requireNonNull(table.columns().get(0).check());
    }

    @Test
    void expressionsAreReadBackAsTheyWere() {
        List<String> expressions = List.of(
                "a > 0",
                "a + b * c - d / e % f",
                "(a + b) * (c - d)",
                "-a < - (b + 1)",
                "a - -5 > -2.50 AND b = 1e5",
                "NOT a AND (b OR NOT (c AND d))",
                "a IS NULL OR b IS NOT NULL",
                "a BETWEEN 1 AND b + 2 AND c NOT BETWEEN d AND e",
                "a IN (1, 2, b) OR c NOT IN ('x', 'it''s')",
                "name LIKE 'a%' AND name NOT ILIKE '%\"b\"_' ",
                "CASE WHEN a > 0 THEN 'p' WHEN a < 0 THEN 'n' ELSE NULL END = 'p'",
                "CASE a WHEN 1 THEN TRUE ELSE FALSE END",
                "CAST(a AS NUMERIC(10, 2)) > b::BIGINT AND c::VARCHAR(5) = 'x'",
                "at > DATE '2020-01-01' AND ts < TIMESTAMP '2020-01-01 10:00:00'",
                "coalesce(a, b, 0) > length(trim(\"Odd Name\")) AND t.a = \"t\".\"a\"",
                "a || 'x' || b <> ''",
                "lower(a) = upper(b) AND now() IS NOT NULL");
        for (String sql : expressions) {
            Expr parsed = expr(sql);
            String printed = SqlPrinter.expr(parsed);
            assertThat(expr(printed)).as(printed).isEqualTo(parsed);
            assertThat(SqlPrinter.expr(expr(printed))).isEqualTo(printed);
        }
    }

    @Test
    void whatADefinitionCannotHoldIsRefused() {
        assertThatThrownBy(() -> SqlPrinter.expr(expr("a IN (SELECT 1)")))
                .isInstanceOfSatisfying(
                        MimirException.class, e -> assertThat(e.sqlState()).isEqualTo(SqlState.FEATURE_NOT_SUPPORTED));
        assertThatThrownBy(() -> SqlPrinter.expr(expr("a = $1")))
                .isInstanceOfSatisfying(
                        MimirException.class, e -> assertThat(e.sqlState()).isEqualTo(SqlState.FEATURE_NOT_SUPPORTED));
    }

    @Test
    void typesAreReadBackAsTheyWere() {
        for (TypeKind kind : TypeKind.values()) {
            if (kind != TypeKind.UNKNOWN) {
                DataType type = DataType.of(kind);
                assertThat(column(SqlPrinter.type(type))).isEqualTo(type);
            }
        }
        assertThat(SqlPrinter.type(column("VARCHAR(12)"))).isEqualTo("varchar(12)");
        assertThat(SqlPrinter.type(column("NUMERIC(10, 3)"))).isEqualTo("numeric(10, 3)");
        assertThat(SqlPrinter.type(column("DECIMAL(8)"))).isEqualTo("numeric(8)");
        assertThat(column("numeric(10, 3)")).isEqualTo(column("NUMERIC(10,3)"));
    }

    private static DataType column(String type) {
        Statement.CreateTable table = (Statement.CreateTable) SqlParser.parse("CREATE TABLE t (a " + type + ")");
        return table.columns().get(0).type();
    }

    @Test
    void aTableDefinitionIsReadBackAsItWas() {
        String sql = """
                CREATE TABLE "Order Line" (
                    id BIGSERIAL PRIMARY KEY,
                    "order" INT NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
                    code VARCHAR(10) UNIQUE DEFAULT 'none' NOT NULL,
                    amount NUMERIC(12, 2) DEFAULT 1.5 * 2 CHECK (amount >= 0),
                    seq INTEGER GENERATED ALWAYS AS IDENTITY,
                    CONSTRAINT uq UNIQUE ("order", code),
                    CHECK (amount < 1000000 OR code = 'big'),
                    FOREIGN KEY ("order", code) REFERENCES other (a, b) ON UPDATE SET NULL
                )
                """;
        Statement.CreateTable parsed = (Statement.CreateTable) SqlParser.parse(sql);
        String printed = SqlPrinter.createTable(parsed);
        Statement.CreateTable again = (Statement.CreateTable) SqlParser.parse(printed);
        assertThat(SqlPrinter.createTable(again)).isEqualTo(printed);
        assertThat(again.columns()).hasSize(5);
        assertThat(again.constraints()).isEqualTo(parsed.constraints());
        assertThat(again.name().name()).isEqualTo("Order Line");
        for (int i = 0; i < parsed.columns().size(); i++) {
            Statement.ColumnDef before = parsed.columns().get(i);
            Statement.ColumnDef after = again.columns().get(i);
            assertThat(after.name()).isEqualTo(before.name());
            assertThat(after.type()).isEqualTo(before.type());
            assertThat(List.of(after.notNull(), after.primaryKey(), after.unique(), after.identity()))
                    .isEqualTo(List.of(before.notNull(), before.primaryKey(), before.unique(), before.identity()));
            assertThat(after.defaultValue()).isEqualTo(before.defaultValue());
            assertThat(after.check()).isEqualTo(before.check());
            assertThat(after.references()).isEqualTo(before.references());
        }
    }
}
