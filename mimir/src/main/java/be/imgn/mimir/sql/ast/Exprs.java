package be.imgn.mimir.sql.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** Generic traversal of expression trees. */
public final class Exprs {

    private static final Map<Class<? extends Expr>, Function<Expr, List<Expr>>> CHILDREN = Map.ofEntries(
            Map.entry(Expr.Negate.class, e -> List.of(((Expr.Negate) e).operand())),
            Map.entry(Expr.Not.class, e -> List.of(((Expr.Not) e).operand())),
            Map.entry(Expr.Binary.class, e -> List.of(((Expr.Binary) e).left(), ((Expr.Binary) e).right())),
            Map.entry(Expr.IsNull.class, e -> List.of(((Expr.IsNull) e).operand())),
            Map.entry(Expr.Between.class, e -> {
                Expr.Between between = (Expr.Between) e;
                return List.of(between.operand(), between.low(), between.high());
            }),
            Map.entry(Expr.InList.class, e -> prepend(((Expr.InList) e).operand(), ((Expr.InList) e).items())),
            Map.entry(Expr.InQuery.class, e -> List.of(((Expr.InQuery) e).operand())),
            Map.entry(Expr.Like.class, e -> List.of(((Expr.Like) e).operand(), ((Expr.Like) e).pattern())),
            Map.entry(Expr.Case.class, e -> caseChildren((Expr.Case) e)),
            Map.entry(Expr.Cast.class, e -> List.of(((Expr.Cast) e).operand())),
            Map.entry(Expr.Call.class, e -> ((Expr.Call) e).args()));

    private static final Map<Class<? extends Expr>, BiFunction<Expr, UnaryOperator<Expr>, Expr>> REBUILD =
            Map.ofEntries(
                    Map.entry(Expr.Negate.class, (e, f) -> new Expr.Negate(f.apply(((Expr.Negate) e).operand()))),
                    Map.entry(Expr.Not.class, (e, f) -> new Expr.Not(f.apply(((Expr.Not) e).operand()))),
                    Map.entry(Expr.Binary.class, (e, f) -> {
                        Expr.Binary binary = (Expr.Binary) e;
                        return new Expr.Binary(binary.op(), f.apply(binary.left()), f.apply(binary.right()));
                    }),
                    Map.entry(Expr.IsNull.class, (e, f) -> {
                        Expr.IsNull test = (Expr.IsNull) e;
                        return new Expr.IsNull(f.apply(test.operand()), test.negated());
                    }),
                    Map.entry(Expr.Between.class, (e, f) -> {
                        Expr.Between between = (Expr.Between) e;
                        return new Expr.Between(
                                f.apply(between.operand()),
                                f.apply(between.low()),
                                f.apply(between.high()),
                                between.negated());
                    }),
                    Map.entry(Expr.InList.class, (e, f) -> {
                        Expr.InList in = (Expr.InList) e;
                        return new Expr.InList(f.apply(in.operand()), all(in.items(), f), in.negated());
                    }),
                    Map.entry(Expr.Like.class, (e, f) -> {
                        Expr.Like like = (Expr.Like) e;
                        return new Expr.Like(
                                f.apply(like.operand()),
                                f.apply(like.pattern()),
                                like.negated(),
                                like.caseInsensitive());
                    }),
                    Map.entry(Expr.Case.class, (e, f) -> caseOf((Expr.Case) e, f)),
                    Map.entry(Expr.Cast.class, (e, f) -> {
                        Expr.Cast cast = (Expr.Cast) e;
                        return new Expr.Cast(f.apply(cast.operand()), cast.type());
                    }),
                    Map.entry(Expr.Call.class, (e, f) -> {
                        Expr.Call call = (Expr.Call) e;
                        return new Expr.Call(call.name(), all(call.args(), f), call.distinct(), call.star());
                    }));

    private Exprs() {}

    /**
     * Rebuilds an expression with its leaves replaced: literals, columns, parameters and subqueries.
     *
     * @param expr the expression
     * @param leaf gives the replacement of a leaf, or the leaf itself
     * @return the rebuilt expression
     */
    public static Expr map(Expr expr, UnaryOperator<Expr> leaf) {
        BiFunction<Expr, UnaryOperator<Expr>, Expr> rebuild = REBUILD.get(expr.getClass());
        return rebuild == null ? leaf.apply(expr) : rebuild.apply(expr, child -> map(child, leaf));
    }

    private static List<Expr> all(List<Expr> items, UnaryOperator<Expr> change) {
        List<Expr> changed = new ArrayList<>();
        items.forEach(item -> changed.add(change.apply(item)));
        return changed;
    }

    private static Expr caseOf(Expr.Case choice, UnaryOperator<Expr> change) {
        List<Expr.When> whens = new ArrayList<>();
        for (Expr.When when : choice.whens()) {
            whens.add(new Expr.When(change.apply(when.condition()), change.apply(when.result())));
        }
        Expr operand = choice.operand() == null ? null : change.apply(choice.operand());
        Expr otherwise = choice.otherwise() == null ? null : change.apply(choice.otherwise());
        return new Expr.Case(operand, whens, otherwise);
    }

    /**
     * Returns the direct subexpressions of an expression. Subqueries are not entered.
     *
     * @param expr the expression
     * @return its children, possibly empty
     */
    public static List<Expr> children(Expr expr) {
        Function<Expr, List<Expr>> children = CHILDREN.get(expr.getClass());
        return children == null ? List.of() : children.apply(expr);
    }

    /**
     * Visits an expression and all its subexpressions, parents first.
     *
     * @param expr the root expression
     * @param visitor called for every node
     */
    public static void walk(Expr expr, Consumer<Expr> visitor) {
        visitor.accept(expr);
        for (Expr child : children(expr)) {
            walk(child, visitor);
        }
    }

    private static List<Expr> prepend(Expr first, List<Expr> rest) {
        List<Expr> all = new ArrayList<>();
        all.add(first);
        all.addAll(rest);
        return all;
    }

    private static List<Expr> caseChildren(Expr.Case expr) {
        List<Expr> all = new ArrayList<>();
        if (expr.operand() != null) {
            all.add(expr.operand());
        }
        for (Expr.When when : expr.whens()) {
            all.add(when.condition());
            all.add(when.result());
        }
        if (expr.otherwise() != null) {
            all.add(expr.otherwise());
        }
        return all;
    }
}
