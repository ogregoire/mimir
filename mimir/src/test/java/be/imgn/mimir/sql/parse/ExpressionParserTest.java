package be.imgn.mimir.sql.parse;

import static be.imgn.mimir.sql.ast.BinaryOp.ADD;
import static be.imgn.mimir.sql.ast.BinaryOp.AND;
import static be.imgn.mimir.sql.ast.BinaryOp.CONCAT;
import static be.imgn.mimir.sql.ast.BinaryOp.EQ;
import static be.imgn.mimir.sql.ast.BinaryOp.GE;
import static be.imgn.mimir.sql.ast.BinaryOp.LT;
import static be.imgn.mimir.sql.ast.BinaryOp.MUL;
import static be.imgn.mimir.sql.ast.BinaryOp.NE;
import static be.imgn.mimir.sql.ast.BinaryOp.OR;
import static be.imgn.mimir.sql.ast.BinaryOp.SUB;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.mimir.DataType;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.BinaryOp;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Query;
import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ExpressionParserTest {

    @Test
    void literals() {
        assertThat(expr("42")).isEqualTo(lit(42L));
        assertThat(expr("-42")).isEqualTo(lit(-42L));
        assertThat(expr("1.50")).isEqualTo(lit(new BigDecimal("1.50")));
        assertThat(expr(".5e1")).isEqualTo(lit(new BigDecimal(".5e1")));
        assertThat(expr("99999999999999999999")).isEqualTo(lit(new BigDecimal("99999999999999999999")));
        assertThat(expr("'it''s'")).isEqualTo(lit("it's"));
        assertThat(expr("TRUE")).isEqualTo(lit(true));
        assertThat(expr("null")).isEqualTo(lit(null));
        assertThat(expr("DATE '2026-01-02'")).isEqualTo(new Expr.Cast(lit("2026-01-02"), DataType.of(TypeKind.DATE)));
    }

    @Test
    void arithmeticPrecedenceAndAssociativity() {
        assertThat(expr("1 + 2 * 3")).isEqualTo(bin(ADD, lit(1L), bin(MUL, lit(2L), lit(3L))));
        assertThat(expr("(1 + 2) * 3")).isEqualTo(bin(MUL, bin(ADD, lit(1L), lit(2L)), lit(3L)));
        assertThat(expr("1 - 2 - 3")).isEqualTo(bin(SUB, bin(SUB, lit(1L), lit(2L)), lit(3L)));
        assertThat(expr("-a * 2")).isEqualTo(bin(MUL, new Expr.Negate(col("a")), lit(2L)));
        assertThat(expr("a || b || 'x'")).isEqualTo(bin(CONCAT, bin(CONCAT, col("a"), col("b")), lit("x")));
    }

    @Test
    void logicalPrecedence() {
        same(
                "a = 1 OR b < 2 AND NOT c >= 3",
                bin(
                        OR,
                        bin(EQ, col("a"), lit(1L)),
                        bin(AND, bin(LT, col("b"), lit(2L)), new Expr.Not(bin(GE, col("c"), lit(3L))))));
        assertThat(expr("a != 1")).isEqualTo(bin(NE, col("a"), lit(1L)));
        assertThat(expr("a <> 1")).isEqualTo(bin(NE, col("a"), lit(1L)));
    }

    @Test
    void predicates() {
        assertThat(expr("a IS NULL")).isEqualTo(new Expr.IsNull(col("a"), false));
        assertThat(expr("a IS NOT NULL")).isEqualTo(new Expr.IsNull(col("a"), true));
        assertThat(expr("a NOTNULL")).isEqualTo(new Expr.IsNull(col("a"), true));
        assertThat(expr("a BETWEEN 1 AND 2 AND b"))
                .isEqualTo(bin(AND, new Expr.Between(col("a"), lit(1L), lit(2L), false), col("b")));
        assertThat(expr("a NOT BETWEEN 1 AND 2")).isEqualTo(new Expr.Between(col("a"), lit(1L), lit(2L), true));
        assertThat(expr("a IN (1, 2)")).isEqualTo(new Expr.InList(col("a"), List.of(lit(1L), lit(2L)), false));
        assertThat(expr("a NOT IN (1)")).isEqualTo(new Expr.InList(col("a"), List.of(lit(1L)), true));
        assertThat(expr("a LIKE 'x%'")).isEqualTo(new Expr.Like(col("a"), lit("x%"), false, false));
        assertThat(expr("a NOT ILIKE 'x%'")).isEqualTo(new Expr.Like(col("a"), lit("x%"), true, true));
        assertThat(expr("a + 1 IN (2)"))
                .isEqualTo(new Expr.InList(bin(ADD, col("a"), lit(1L)), List.of(lit(2L)), false));
    }

    @Test
    void castsCallsAndCase() {
        assertThat(expr("a::int + 1"))
                .isEqualTo(bin(ADD, new Expr.Cast(col("a"), DataType.of(TypeKind.INTEGER)), lit(1L)));
        assertThat(expr("CAST(a AS numeric(10, 2))"))
                .isEqualTo(new Expr.Cast(col("a"), new DataType(TypeKind.NUMERIC, 10, 2)));
        assertThat(expr("a::double precision")).isEqualTo(new Expr.Cast(col("a"), DataType.of(TypeKind.DOUBLE)));
        assertThat(expr("a::timestamp with time zone"))
                .isEqualTo(new Expr.Cast(col("a"), DataType.of(TypeKind.TIMESTAMPTZ)));
        assertThat(expr("a::character varying(5)"))
                .isEqualTo(new Expr.Cast(col("a"), new DataType(TypeKind.TEXT, 5, 0)));
        assertThat(expr("count(*)")).isEqualTo(new Expr.Call("count", List.of(), false, true));
        assertThat(expr("COUNT(DISTINCT a)")).isEqualTo(new Expr.Call("count", List.of(col("a")), true, false));
        assertThat(expr("now()")).isEqualTo(new Expr.Call("now", List.of(), false, false));
        assertThat(expr("CASE WHEN a THEN 1 ELSE 2 END"))
                .isEqualTo(new Expr.Case(null, List.of(new Expr.When(col("a"), lit(1L))), lit(2L)));
        assertThat(expr("CASE a WHEN 1 THEN 'x' END"))
                .isEqualTo(new Expr.Case(col("a"), List.of(new Expr.When(lit(1L), lit("x"))), null));
    }

    @Test
    void namesParametersAndSubqueries() {
        assertThat(expr("t.a")).isEqualTo(new Expr.Column("t", "a"));
        assertThat(expr("Foo")).isEqualTo(col("foo"));
        assertThat(expr("\"Foo\"\"Bar\"")).isEqualTo(col("Foo\"Bar"));
        assertThat(expr("$2 + $1")).isEqualTo(bin(ADD, new Expr.Param(2), new Expr.Param(1)));
        assertThat(expr("EXISTS (SELECT 1)")).isInstanceOf(Expr.Exists.class);
        assertThat(expr("(SELECT 1)")).isInstanceOf(Expr.Subquery.class);
        assertThat(expr("a IN (SELECT 1)")).isInstanceOf(Expr.InQuery.class);
    }

    private static void same(String sql, Expr expected) {
        assertThat(expr(sql)).isEqualTo(expected);
    }

    private static Expr expr(String sql) {
        Query query = (Query) SqlParser.parse("SELECT " + sql);
        Query.Select select = (Query.Select) query.body();
        return ((Query.Output) select.items().getFirst()).expr();
    }

    private static Expr lit(@Nullable Object value) {
        return new Expr.Literal(value);
    }

    private static Expr col(String name) {
        return new Expr.Column(null, name);
    }

    private static Expr bin(BinaryOp op, Expr left, Expr right) {
        return new Expr.Binary(op, left, right);
    }
}
