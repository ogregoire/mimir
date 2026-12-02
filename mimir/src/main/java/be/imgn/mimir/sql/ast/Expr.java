package be.imgn.mimir.sql.ast;

import be.imgn.mimir.type.DataType;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A scalar expression. */
public sealed interface Expr {

    /**
     * A constant: {@code Long}, {@code BigDecimal}, {@code String}, {@code Boolean} or null.
     *
     * @param value the constant value, or null for SQL NULL
     */
    record Literal(@Nullable Object value) implements Expr {}

    /**
     * A column reference, optionally qualified by a table name or alias.
     *
     * @param qualifier the table name or alias qualifying the name, or null
     * @param name the name
     * @param position the one-based position in the SQL text, for error messages
     */
    record Column(@Nullable String qualifier, String name, int position) implements Expr {}

    /**
     * A statement parameter, numbered from one.
     *
     * @param index the one-based parameter index
     */
    record Param(int index) implements Expr {}

    /**
     * Arithmetic negation.
     *
     * @param operand the operand
     */
    record Negate(Expr operand) implements Expr {}

    /**
     * Logical negation.
     *
     * @param operand the operand
     */
    record Not(Expr operand) implements Expr {}

    /**
     * A binary operation.
     *
     * @param op the operator
     * @param left the left operand
     * @param right the right operand
     */
    record Binary(BinaryOp op, Expr left, Expr right) implements Expr {}

    /**
     * {@code operand IS [NOT] NULL}.
     *
     * @param operand the operand
     * @param negated whether the test is negated with NOT
     */
    record IsNull(Expr operand, boolean negated) implements Expr {}

    /**
     * {@code operand [NOT] BETWEEN low AND high}.
     *
     * @param operand the operand
     * @param low the lower bound
     * @param high the upper bound
     * @param negated whether the test is negated with NOT
     */
    record Between(Expr operand, Expr low, Expr high, boolean negated) implements Expr {}

    /**
     * {@code operand [NOT] IN (items)}.
     *
     * @param operand the operand
     * @param items the listed expressions
     * @param negated whether the test is negated with NOT
     */
    record InList(Expr operand, List<Expr> items, boolean negated) implements Expr {}

    /**
     * {@code operand [NOT] IN (query)}.
     *
     * @param operand the operand
     * @param query the subquery
     * @param negated whether the test is negated with NOT
     */
    record InQuery(Expr operand, Query query, boolean negated) implements Expr {}

    /**
     * {@code operand [NOT] LIKE pattern} or {@code ILIKE}.
     *
     * @param operand the operand
     * @param pattern the pattern
     * @param negated whether the test is negated with NOT
     * @param caseInsensitive whether the match ignores case
     */
    record Like(Expr operand, Expr pattern, boolean negated, boolean caseInsensitive) implements Expr {}

    /**
     * {@code CASE [operand] WHEN ... THEN ... [ELSE ...] END}.
     *
     * @param operand the operand
     * @param whens the WHEN branches
     * @param otherwise the ELSE result, or null
     */
    record Case(
            @Nullable Expr operand,
            List<When> whens,
            @Nullable Expr otherwise) implements Expr {}

    /**
     * One {@code WHEN condition THEN result} branch.
     *
     * @param condition the condition
     * @param result the result
     */
    record When(Expr condition, Expr result) {}

    /**
     * {@code CAST(operand AS type)} or {@code operand::type}.
     *
     * @param operand the operand
     * @param type the data type
     */
    record Cast(Expr operand, DataType type) implements Expr {}

    /**
     * A function or aggregate call; {@code star} is {@code COUNT(*)}.
     *
     * @param name the name
     * @param args the arguments
     * @param distinct whether DISTINCT was given
     * @param star whether the argument list is a star
     * @param position the one-based position in the SQL text, for error messages
     */
    record Call(String name, List<Expr> args, boolean distinct, boolean star, int position) implements Expr {}

    /**
     * A scalar subquery.
     *
     * @param query the subquery
     */
    record Subquery(Query query) implements Expr {}

    /**
     * {@code EXISTS (query)}.
     *
     * @param query the subquery
     */
    record Exists(Query query) implements Expr {}
}
