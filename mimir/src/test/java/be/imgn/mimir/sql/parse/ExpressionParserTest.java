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

import be.imgn.mimir.sql.ast.BinaryOp;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.type.DataType;
import be.imgn.mimir.type.TypeKind;
import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ExpressionParserTest {

    @Test
    void literals() {
        same("42", lit(42L));
        same("-42", lit(-42L));
        same("1.50", lit(new BigDecimal("1.50")));
        same(".5e1", lit(new BigDecimal(".5e1")));
        same("99999999999999999999", lit(new BigDecimal("99999999999999999999")));
        same("'it''s'", lit("it's"));
        same("TRUE", lit(true));
        same("null", lit(null));
        same("DATE '2026-01-02'", new Expr.Cast(lit("2026-01-02"), DataType.of(TypeKind.DATE)));
    }

    @Test
    void arithmeticPrecedenceAndAssociativity() {
        same("1 + 2 * 3", bin(ADD, lit(1L), bin(MUL, lit(2L), lit(3L))));
        same("(1 + 2) * 3", bin(MUL, bin(ADD, lit(1L), lit(2L)), lit(3L)));
        same("1 - 2 - 3", bin(SUB, bin(SUB, lit(1L), lit(2L)), lit(3L)));
        same("-a * 2", bin(MUL, new Expr.Negate(col("a")), lit(2L)));
        same("a || b || 'x'", bin(CONCAT, bin(CONCAT, col("a"), col("b")), lit("x")));
    }

    @Test
    void logicalPrecedence() {
        same(
                "a = 1 OR b < 2 AND NOT c >= 3",
                bin(
                        OR,
                        bin(EQ, col("a"), lit(1L)),
                        bin(AND, bin(LT, col("b"), lit(2L)), new Expr.Not(bin(GE, col("c"), lit(3L))))));
        same("a != 1", bin(NE, col("a"), lit(1L)));
        same("a <> 1", bin(NE, col("a"), lit(1L)));
    }

    @Test
    void predicates() {
        same("a IS NULL", new Expr.IsNull(col("a"), false));
        same("a IS NOT NULL", new Expr.IsNull(col("a"), true));
        same("a NOTNULL", new Expr.IsNull(col("a"), true));
        same("a BETWEEN 1 AND 2 AND b", bin(AND, new Expr.Between(col("a"), lit(1L), lit(2L), false), col("b")));
        same("a NOT BETWEEN 1 AND 2", new Expr.Between(col("a"), lit(1L), lit(2L), true));
        same("a IN (1, 2)", new Expr.InList(col("a"), List.of(lit(1L), lit(2L)), false));
        same("a NOT IN (1)", new Expr.InList(col("a"), List.of(lit(1L)), true));
        same("a LIKE 'x%'", new Expr.Like(col("a"), lit("x%"), false, false));
        same("a NOT ILIKE 'x%'", new Expr.Like(col("a"), lit("x%"), true, true));
        same("a + 1 IN (2)", new Expr.InList(bin(ADD, col("a"), lit(1L)), List.of(lit(2L)), false));
    }

    @Test
    void castsCallsAndCase() {
        same("a::int + 1", bin(ADD, new Expr.Cast(col("a"), DataType.of(TypeKind.INTEGER)), lit(1L)));
        same("CAST(a AS numeric(10, 2))", new Expr.Cast(col("a"), new DataType(TypeKind.NUMERIC, 10, 2)));
        same("a::double precision", new Expr.Cast(col("a"), DataType.of(TypeKind.DOUBLE)));
        same("a::timestamp with time zone", new Expr.Cast(col("a"), DataType.of(TypeKind.TIMESTAMPTZ)));
        same("a::character varying(5)", new Expr.Cast(col("a"), new DataType(TypeKind.TEXT, 5, 0)));
        same("count(*)", new Expr.Call("count", List.of(), false, true, 8));
        same("COUNT(DISTINCT a)", new Expr.Call("count", List.of(col("a")), true, false, 8));
        same("now()", new Expr.Call("now", List.of(), false, false, 8));
        same("CASE WHEN a THEN 1 ELSE 2 END", new Expr.Case(null, List.of(new Expr.When(col("a"), lit(1L))), lit(2L)));
        same("CASE a WHEN 1 THEN 'x' END", new Expr.Case(col("a"), List.of(new Expr.When(lit(1L), lit("x"))), null));
    }

    @Test
    void namesParametersAndSubqueries() {
        same("t.a", new Expr.Column("t", "a", 8));
        same("Foo", col("foo"));
        same("\"Foo\"\"Bar\"", col("Foo\"Bar"));
        same("$2 + ?", bin(ADD, new Expr.Param(2), new Expr.Param(1)));
        assertThat(expr("EXISTS (SELECT 1)")).isInstanceOf(Expr.Exists.class);
        assertThat(expr("(SELECT 1)")).isInstanceOf(Expr.Subquery.class);
        assertThat(expr("a IN (SELECT 1)")).isInstanceOf(Expr.InQuery.class);
    }

    /** Compares expressions ignoring the source positions they carry. */
    private static void same(String sql, Expr expected) {
        assertThat(withoutPositions(expr(sql))).isEqualTo(withoutPositions(expected));
    }

    private static String withoutPositions(Expr expr) {
        return expr.toString().replaceAll("position=\\d+", "position=_");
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
        return new Expr.Column(null, name, 8);
    }

    private static Expr bin(BinaryOp op, Expr left, Expr right) {
        return new Expr.Binary(op, left, right);
    }
}
