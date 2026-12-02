package be.imgn.mimir.sql.parse;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.QualifiedName;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.sql.ast.ReferentialAction;
import be.imgn.mimir.sql.ast.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StatementParserTest {

    @Test
    void selectWithEveryClause() {
        Query query = (Query) SqlParser.parse("""
                SELECT DISTINCT t.*, a AS x, b y, count(*)
                FROM public.t AS t LEFT JOIN u ON t.id = u.id, v
                WHERE a > 1 GROUP BY a, b HAVING count(*) > 2
                ORDER BY a DESC NULLS LAST, b LIMIT 10 OFFSET $1;
                """);
        Query.Select select = (Query.Select) query.body();

        assertThat(select.distinct()).isTrue();
        assertThat(select.items()).hasSize(4);
        assertThat(select.items().get(0)).isEqualTo(new Query.Star("t"));
        assertThat(((Query.Output) select.items().get(1)).alias()).isEqualTo("x");
        assertThat(((Query.Output) select.items().get(2)).alias()).isEqualTo("y");
        Query.Join cross = (Query.Join) requireNonNull(select.from());
        assertThat(cross.kind()).isEqualTo(Query.JoinKind.CROSS);
        Query.Join left = (Query.Join) cross.left();
        assertThat(left.kind()).isEqualTo(Query.JoinKind.LEFT);
        assertThat(((Query.Table) left.left()).name()).isEqualTo(new QualifiedName("public", "t"));
        assertThat(((Query.Table) left.left()).alias()).isEqualTo("t");
        assertThat(select.where()).isNotNull();
        assertThat(select.groupBy()).hasSize(2);
        assertThat(select.having()).isNotNull();
        assertThat(query.orderBy()).hasSize(2);
        assertThat(query.orderBy().get(0).descending()).isTrue();
        assertThat(query.orderBy().get(0).nullsFirst()).isFalse();
        assertThat(query.orderBy().get(1).nullsFirst()).isNull();
        assertThat(query.limit()).isEqualTo(new Expr.Literal(10L));
        assertThat(query.offset()).isEqualTo(new Expr.Param(1));
    }

    @Test
    void setOperationsBindIntersectTighter() {
        Query query = (Query) SqlParser.parse("SELECT 1 UNION ALL SELECT 2 INTERSECT SELECT 3 EXCEPT (SELECT 4)");
        Query.SetOperation except = (Query.SetOperation) query.body();

        assertThat(except.op()).isEqualTo(Query.SetOp.EXCEPT);
        assertThat(except.right()).isInstanceOf(Query.Nested.class);
        Query.SetOperation union = (Query.SetOperation) except.left();
        assertThat(union.op()).isEqualTo(Query.SetOp.UNION);
        assertThat(union.all()).isTrue();
        assertThat(((Query.SetOperation) union.right()).op()).isEqualTo(Query.SetOp.INTERSECT);
    }

    @Test
    void commonTableExpressionsAndDerivedTables() {
        Query query = (Query)
                SqlParser.parse("WITH a (x) AS (SELECT 1), b AS (VALUES (1), (2)) SELECT * FROM (SELECT x FROM a) s");

        assertThat(query.with()).extracting(Query.Cte::name).containsExactly("a", "b");
        assertThat(query.with().get(0).columns()).containsExactly("x");
        assertThat(((Query.Values) query.with().get(1).query().body()).rows()).hasSize(2);
        assertThat(((Query.Derived) requireNonNull(((Query.Select) query.body()).from())).alias())
                .isEqualTo("s");
    }

    @Test
    void insertForms() {
        Statement.Insert insert = (Statement.Insert) SqlParser.parse(
                "INSERT INTO t (a, b) VALUES (1, 'x'), (2, 'y') ON CONFLICT (a) DO UPDATE SET b = 'z' WHERE t.a > 0"
                        + " RETURNING a, b");
        assertThat(insert.table()).isEqualTo(new QualifiedName(null, "t"));
        assertThat(insert.columns()).containsExactly("a", "b");
        assertThat(((Query.Values) insert.source().body()).rows()).hasSize(2);
        Statement.OnConflict onConflict = requireNonNull(insert.onConflict());
        assertThat(onConflict.columns()).containsExactly("a");
        assertThat(onConflict.updates()).hasSize(1);
        assertThat(onConflict.where()).isNotNull();
        assertThat(insert.returning()).hasSize(2);

        Statement.Insert fromSelect = (Statement.Insert) SqlParser.parse("INSERT INTO t (SELECT * FROM u)");
        assertThat(fromSelect.columns()).isEmpty();
        assertThat(fromSelect.source().body()).isInstanceOf(Query.Nested.class);

        Statement.Insert defaults =
                (Statement.Insert) SqlParser.parse("INSERT INTO t DEFAULT VALUES ON CONFLICT DO NOTHING");
        assertThat(((Query.Values) defaults.source().body()).rows()).containsExactly(List.of());
        assertThat(requireNonNull(defaults.onConflict()).updates()).isEmpty();
    }

    @Test
    void updateAndDelete() {
        Statement.Update update = (Statement.Update)
                SqlParser.parse("UPDATE t AS x SET a = a + 1, b = DEFAULT_B WHERE id = 1 RETURNING *");
        assertThat(update.alias()).isEqualTo("x");
        assertThat(update.assignments())
                .extracting(Statement.Assignment::column)
                .containsExactly("a", "b");
        assertThat(update.where()).isNotNull();
        assertThat(update.returning()).containsExactly(new Query.Star(null));

        Statement.Delete delete = (Statement.Delete) SqlParser.parse("DELETE FROM s.t WHERE a IS NULL");
        assertThat(delete.table()).isEqualTo(new QualifiedName("s", "t"));
        assertThat(delete.alias()).isNull();
        assertThat(SqlParser.parse("TRUNCATE TABLE t")).isInstanceOf(Statement.Truncate.class);
    }

    @Test
    void createTableWithConstraints() {
        Statement.CreateTable create = (Statement.CreateTable) SqlParser.parse("""
                CREATE TABLE IF NOT EXISTS orders (
                    id BIGSERIAL PRIMARY KEY,
                    customer_id INT NOT NULL REFERENCES customers (id),
                    code VARCHAR(10) UNIQUE DEFAULT 'none' NOT NULL,
                    amount NUMERIC(12, 2) CHECK (amount >= 0),
                    seq INTEGER GENERATED ALWAYS AS IDENTITY,
                    created TIMESTAMP WITH TIME ZONE DEFAULT now(),
                    CONSTRAINT uq UNIQUE (customer_id, code),
                    CHECK (amount < 1000000),
                    FOREIGN KEY (customer_id) REFERENCES customers
                )
                """);

        assertThat(create.ifNotExists()).isTrue();
        assertThat(create.columns())
                .extracting(Statement.ColumnDef::name)
                .containsExactly("id", "customer_id", "code", "amount", "seq", "created");
        Statement.ColumnDef id = create.columns().get(0);
        assertThat(id.type()).isEqualTo(DataType.of(TypeKind.BIGINT));
        assertThat(id.identity()).isTrue();
        assertThat(id.primaryKey()).isTrue();
        Statement.ColumnDef customer = create.columns().get(1);
        assertThat(customer.notNull()).isTrue();
        assertThat(requireNonNull(customer.references()).columns()).containsExactly("id");
        Statement.ColumnDef code = create.columns().get(2);
        assertThat(code.type()).isEqualTo(new DataType(TypeKind.TEXT, 10, 0));
        assertThat(code.unique()).isTrue();
        assertThat(code.notNull()).isTrue();
        assertThat(code.defaultValue()).isEqualTo(new Expr.Literal("none"));
        assertThat(create.columns().get(3).check()).isNotNull();
        assertThat(create.columns().get(4).identity()).isTrue();
        assertThat(create.columns().get(5).type()).isEqualTo(DataType.of(TypeKind.TIMESTAMPTZ));
        assertThat(create.constraints()).hasSize(3);
        assertThat(create.constraints().get(0)).isEqualTo(new Statement.Unique("uq", List.of("customer_id", "code")));
        assertThat(create.constraints().get(2)).isInstanceOf(Statement.ForeignKey.class);
    }

    @Test
    void foreignKeyActions() {
        Statement.CreateTable create = (Statement.CreateTable) SqlParser.parse("""
                CREATE TABLE c (
                    a INT REFERENCES p ON DELETE CASCADE ON UPDATE SET NULL NOT NULL,
                    b INT REFERENCES p (id) MATCH SIMPLE ON UPDATE restrict NOT DEFERRABLE INITIALLY IMMEDIATE,
                    action INT,
                    FOREIGN KEY (a, b) REFERENCES q (x, y) ON DELETE SET DEFAULT ON UPDATE NO ACTION
                )
                """);

        Statement.ColumnDef a = create.columns().get(0);
        assertThat(a.notNull()).isTrue();
        assertThat(requireNonNull(a.references()).onDelete()).isEqualTo(ReferentialAction.CASCADE);
        assertThat(requireNonNull(a.references()).onUpdate()).isEqualTo(ReferentialAction.SET_NULL);
        Statement.Reference b = requireNonNull(create.columns().get(1).references());
        assertThat(b.onDelete()).isEqualTo(ReferentialAction.NO_ACTION);
        assertThat(b.onUpdate()).isEqualTo(ReferentialAction.RESTRICT);
        assertThat(create.columns().get(2).name()).isEqualTo("action");
        Statement.ForeignKey key = (Statement.ForeignKey) create.constraints().get(0);
        assertThat(key.references().onDelete()).isEqualTo(ReferentialAction.SET_DEFAULT);
        assertThat(key.references().onUpdate()).isEqualTo(ReferentialAction.NO_ACTION);
        assertThatThrownBy(() -> SqlParser.parse("CREATE TABLE c (a INT REFERENCES p DEFERRABLE)"))
                .hasFieldOrPropertyWithValue("sqlState", SqlState.FEATURE_NOT_SUPPORTED);
        assertThatThrownBy(() -> SqlParser.parse("CREATE TABLE c (a INT REFERENCES p ON DELETE NO)"))
                .hasFieldOrPropertyWithValue("sqlState", SqlState.SYNTAX_ERROR);
    }

    @Test
    void alterTable() {
        Statement.AlterTable alter = (Statement.AlterTable) SqlParser.parse("""
                ALTER TABLE IF EXISTS public.t
                    ADD COLUMN IF NOT EXISTS a INT NOT NULL DEFAULT 1,
                    ADD b TEXT REFERENCES p,
                    DROP COLUMN IF EXISTS c CASCADE,
                    DROP d RESTRICT,
                    ALTER COLUMN e SET DATA TYPE NUMERIC(8, 2) USING e * 2,
                    ALTER f TYPE TEXT,
                    ALTER COLUMN g SET DEFAULT now(),
                    ALTER COLUMN g DROP DEFAULT,
                    ALTER h SET NOT NULL,
                    ALTER h DROP NOT NULL,
                    ADD CONSTRAINT k PRIMARY KEY (a, b),
                    ADD CHECK (a > 0),
                    DROP CONSTRAINT IF EXISTS k CASCADE,
                    RENAME TO u,
                    RENAME COLUMN a TO z,
                    RENAME b TO y,
                    RENAME CONSTRAINT k TO l
                """);

        assertThat(alter.ifExists()).isTrue();
        assertThat(alter.name()).isEqualTo(new QualifiedName("public", "t"));
        List<Statement.AlterAction> actions = alter.actions();
        assertThat(actions).hasSize(17);
        Statement.AddColumn add = (Statement.AddColumn) actions.get(0);
        assertThat(add.ifNotExists()).isTrue();
        assertThat(add.column().notNull()).isTrue();
        assertThat(((Statement.AddColumn) actions.get(1)).column().references()).isNotNull();
        assertThat(actions.get(2)).isEqualTo(new Statement.DropColumn("c", true, true));
        assertThat(actions.get(3)).isEqualTo(new Statement.DropColumn("d", false, false));
        Statement.AlterType type = (Statement.AlterType) actions.get(4);
        assertThat(type.type()).isEqualTo(new DataType(TypeKind.NUMERIC, 8, 2));
        assertThat(type.using()).isNotNull();
        assertThat(actions.get(5)).isEqualTo(new Statement.AlterType("f", DataType.of(TypeKind.TEXT), null));
        assertThat(((Statement.SetDefault) actions.get(6)).text()).isEqualTo("now()");
        assertThat(actions.get(7)).isEqualTo(new Statement.SetDefault("g", null, null));
        assertThat(actions.get(8)).isEqualTo(new Statement.SetNotNull("h", true));
        assertThat(actions.get(9)).isEqualTo(new Statement.SetNotNull("h", false));
        assertThat(actions.get(10))
                .isEqualTo(new Statement.AddConstraint(new Statement.PrimaryKey("k", List.of("a", "b"))));
        assertThat(actions.get(11)).isInstanceOf(Statement.AddConstraint.class);
        assertThat(actions.get(12)).isEqualTo(new Statement.DropConstraint("k", true, true));
        assertThat(actions.get(13)).isEqualTo(new Statement.RenameTable("u"));
        assertThat(actions.get(14)).isEqualTo(new Statement.RenameColumn("a", "z"));
        assertThat(actions.get(15)).isEqualTo(new Statement.RenameColumn("b", "y"));
        assertThat(actions.get(16)).isEqualTo(new Statement.RenameConstraint("k", "l"));
        assertThatThrownBy(() -> SqlParser.parse("ALTER TABLE t ALTER COLUMN a SET TYPE INT"))
                .isInstanceOf(MimirException.class);
        assertThat(((Statement.CreateTable) SqlParser.parse("CREATE TABLE t (alter INT, add INT, rename INT)"))
                        .columns())
                .hasSize(3);
    }

    @Test
    void indexesAndDrops() {
        Statement.CreateIndex index =
                (Statement.CreateIndex) SqlParser.parse("CREATE UNIQUE INDEX IF NOT EXISTS i ON t (a, b DESC)");
        assertThat(index.unique()).isTrue();
        assertThat(index.ifNotExists()).isTrue();
        assertThat(index.name()).isEqualTo("i");
        assertThat(index.columns())
                .containsExactly(new Statement.IndexColumn("a", false), new Statement.IndexColumn("b", true));
        assertThat(((Statement.CreateIndex) SqlParser.parse("CREATE INDEX ON t (a)")).name())
                .isNull();

        Statement.DropTable drop = (Statement.DropTable) SqlParser.parse("DROP TABLE IF EXISTS a, s.b");
        assertThat(drop.ifExists()).isTrue();
        assertThat(drop.names()).containsExactly(new QualifiedName(null, "a"), new QualifiedName("s", "b"));
        assertThat(SqlParser.parse("DROP INDEX i")).isInstanceOf(Statement.DropIndex.class);
    }

    @Test
    void transactionControl() {
        assertThat(SqlParser.parse("BEGIN")).isEqualTo(new Statement.Begin(null));
        assertThat(SqlParser.parse("START TRANSACTION ISOLATION LEVEL REPEATABLE READ"))
                .isEqualTo(new Statement.Begin(Statement.Isolation.REPEATABLE_READ));
        assertThat(SqlParser.parse("BEGIN WORK ISOLATION LEVEL READ COMMITTED"))
                .isEqualTo(new Statement.Begin(Statement.Isolation.READ_COMMITTED));
        assertThat(SqlParser.parse("COMMIT")).isEqualTo(new Statement.Commit());
        assertThat(SqlParser.parse("END")).isEqualTo(new Statement.Commit());
        assertThat(SqlParser.parse("ROLLBACK")).isEqualTo(new Statement.Rollback(null));
        assertThat(SqlParser.parse("ROLLBACK TO SAVEPOINT s1")).isEqualTo(new Statement.Rollback("s1"));
        assertThat(SqlParser.parse("SAVEPOINT s1")).isEqualTo(new Statement.Savepoint("s1"));
        assertThat(SqlParser.parse("RELEASE SAVEPOINT s1")).isEqualTo(new Statement.Release("s1"));
        assertThat(SqlParser.parse("EXPLAIN SELECT 1")).isInstanceOf(Statement.Explain.class);
    }

    @Test
    void scriptsAndComments() {
        List<Statement> statements = SqlParser.parseScript("""
                -- leading comment
                ;; SELECT 1; /* block /* nested */ comment */ SELECT 2 ;
                COMMIT
                """);
        assertThat(statements).hasSize(3);
        assertThat(SqlParser.parseScript("  -- nothing\n")).isEmpty();
    }

    @Test
    void nonReservedKeywordsAreIdentifiers() {
        Query query = (Query) SqlParser.parse("SELECT key, level, first FROM index WHERE read = 1");
        assertThat(((Query.Select) query.body()).items()).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "SELECT",
                "SELECT 1 FROM",
                "SELECT 1 2",
                "SELECT (1",
                "SELECT * FROM t WHERE",
                "SELECT * FROM (SELECT 1)",
                "SELECT 'abc",
                "SELECT \"abc",
                "SELECT 1 /* open",
                "SELECT a NOT 1",
                "SELECT 1 #",
                "SELECT $",
                "INSERT t VALUES (1)",
                "UPDATE t a = 1",
                "CREATE TABLE t",
                "CREATE TABLE t (a)",
                "CREATE VIEW v AS SELECT 1",
                "DROP t",
                "FROM t",
                "SELECT 1; garbage",
                ""
            })
    void rejectsInvalidSql(String sql) {
        assertThatThrownBy(() -> SqlParser.parse(sql))
                .isInstanceOf(MimirException.class)
                .hasFieldOrPropertyWithValue("sqlState", "42601");
    }

    @Test
    void errorsNameTheOffendingTokenAndPosition() {
        assertThatThrownBy(() -> SqlParser.parse("SELECT a FORM t"))
                .hasMessage("syntax error at or near \"t\" (position 15)");
        assertThatThrownBy(() -> SqlParser.parse("SELECT a +")).hasMessage("syntax error at end of input");
        assertThatThrownBy(() -> SqlParser.parse("SELECT a::nosuchtype"))
                .hasMessage("type \"nosuchtype\" does not exist")
                .hasFieldOrPropertyWithValue("sqlState", "42704");
    }
}
