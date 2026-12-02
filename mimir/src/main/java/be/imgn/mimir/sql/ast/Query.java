package be.imgn.mimir.sql.ast;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A query expression: a body with optional common table expressions, ordering and row limits.
 *
 * @param with the common table expressions, possibly empty
 * @param body the {@code SELECT}, {@code VALUES} or set operation
 * @param orderBy the sort keys, possibly empty
 * @param limit the {@code LIMIT} expression, if any
 * @param offset the {@code OFFSET} expression, if any
 */
public record Query(
        List<Cte> with,
        Body body,
        List<OrderItem> orderBy,
        @Nullable Expr limit,
        @Nullable Expr offset) implements Statement {

    /**
     * A named subquery of a {@code WITH} clause.
     *
     * @param name the name
     * @param columns the column names, possibly empty
     * @param query the subquery
     */
    public record Cte(String name, List<String> columns, Query query) {}

    /**
     * One {@code ORDER BY} key. {@code nullsFirst} is null when not specified.
     *
     * @param expr the expression
     * @param descending whether the order is descending
     * @param nullsFirst whether nulls sort first, or null if unspecified
     */
    public record OrderItem(
            Expr expr, boolean descending, @Nullable Boolean nullsFirst) {}

    /** The body of a query. */
    public sealed interface Body {}

    /**
     * A {@code SELECT} block.
     *
     * @param distinct whether DISTINCT was given
     * @param items the listed expressions
     * @param from the FROM clause, or null
     * @param where the WHERE condition, or null
     * @param groupBy the GROUP BY expressions, possibly empty
     * @param having the HAVING condition, or null
     */
    public record Select(
            boolean distinct,
            List<SelectItem> items,
            @Nullable TableRef from,
            @Nullable Expr where,
            List<Expr> groupBy,
            @Nullable Expr having)
            implements Body {}

    /**
     * A {@code VALUES} list.
     *
     * @param rows the rows of expressions
     */
    public record Values(List<List<Expr>> rows) implements Body {}

    /**
     * {@code UNION}, {@code INTERSECT} or {@code EXCEPT} of two bodies.
     *
     * @param op the operator
     * @param all whether duplicates are kept
     * @param left the left operand
     * @param right the right operand
     */
    public record SetOperation(SetOp op, boolean all, Body left, Body right) implements Body {}

    /**
     * A parenthesised query used as an operand of a set operation.
     *
     * @param query the subquery
     */
    public record Nested(Query query) implements Body {}

    /** The set operators. */
    public enum SetOp {
        /** {@code UNION}. */
        UNION,
        /** {@code INTERSECT}. */
        INTERSECT,
        /** {@code EXCEPT}. */
        EXCEPT
    }

    /** An entry of a select list. */
    public sealed interface SelectItem {}

    /**
     * {@code *} or {@code qualifier.*}.
     *
     * @param qualifier the table name or alias qualifying the name, or null
     */
    public record Star(@Nullable String qualifier) implements SelectItem {}

    /**
     * An expression with an optional alias.
     *
     * @param expr the expression
     * @param alias the alias, or null
     */
    public record Output(Expr expr, @Nullable String alias) implements SelectItem {}

    /** An entry of a {@code FROM} clause. */
    public sealed interface TableRef {}

    /**
     * A table referenced by name.
     *
     * @param name the name
     * @param alias the alias, or null
     * @param position the one-based position in the SQL text, for error messages
     */
    public record Table(QualifiedName name, @Nullable String alias, int position) implements TableRef {}

    /**
     * A subquery in {@code FROM}.
     *
     * @param query the subquery
     * @param alias the alias, or null
     */
    public record Derived(Query query, String alias) implements TableRef {}

    /**
     * A join; {@code on} is null for a cross join.
     *
     * @param kind the kind
     * @param left the left operand
     * @param right the right operand
     * @param on the join condition, or null
     */
    public record Join(
            JoinKind kind,
            TableRef left,
            TableRef right,
            @Nullable Expr on) implements TableRef {}

    /** The kinds of join. */
    public enum JoinKind {
        /** {@code INNER JOIN}. */
        INNER,
        /** {@code LEFT OUTER JOIN}. */
        LEFT,
        /** {@code RIGHT OUTER JOIN}. */
        RIGHT,
        /** {@code FULL OUTER JOIN}. */
        FULL,
        /** {@code CROSS JOIN} or a comma. */
        CROSS
    }
}
