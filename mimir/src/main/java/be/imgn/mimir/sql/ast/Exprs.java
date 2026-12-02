package be.imgn.mimir.sql.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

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

    private Exprs() {}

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
