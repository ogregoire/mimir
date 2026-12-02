package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.sql.ast.BinaryOp;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Exprs;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The hash keys of a join: the top-level {@code AND}ed equalities of its condition that compare an expression over the
 * left input with one over the right input.
 *
 * <p>Both sides of a pair are brought to their common type, so equal values hash alike. Keys only narrow the candidate
 * rows: the join still evaluates its whole condition.
 */
final class JoinKeys {

    private static final Set<Class<? extends Expr>> NOT_HASHABLE =
            Set.of(Expr.Subquery.class, Expr.Exists.class, Expr.InQuery.class);

    private final Scope left;
    private final Scope right;
    private final ExprCompiler leftCompiler;
    private final ExprCompiler rightCompiler;
    private final List<Eval> leftKeys = new ArrayList<>();
    private final List<Eval> rightKeys = new ArrayList<>();

    private JoinKeys(Scope left, Scope right, ExprCompiler.Params params) {
        this.left = left;
        this.right = right;
        this.leftCompiler = new ExprCompiler(left, params);
        this.rightCompiler = new ExprCompiler(right, params);
    }

    /** Extracts the keys of a join condition; there are none when it has no usable equality. */
    static JoinKeys of(@Nullable Expr condition, Scope left, Scope right, ExprCompiler.Params params) {
        JoinKeys keys = new JoinKeys(left, right, params);
        if (condition != null) {
            keys.collect(condition);
        }
        return keys;
    }

    /** The key expressions over a left row. */
    Eval[] left() {
        return leftKeys.toArray(Eval[]::new);
    }

    /** The key expressions over a right row, in the same order. */
    Eval[] right() {
        return rightKeys.toArray(Eval[]::new);
    }

    private void collect(Expr condition) {
        if (!(condition instanceof Expr.Binary binary)) {
            return;
        }
        if (binary.op() == BinaryOp.AND) {
            collect(binary.left());
            collect(binary.right());
        } else if (binary.op() == BinaryOp.EQ) {
            if (covers(left, right, binary.left()) && covers(right, left, binary.right())) {
                add(binary.left(), binary.right());
            } else if (covers(left, right, binary.right()) && covers(right, left, binary.left())) {
                add(binary.right(), binary.left());
            }
        }
    }

    private void add(Expr leftExpr, Expr rightExpr) {
        Typed leftKey = leftCompiler.compile(leftExpr);
        Typed rightKey = rightCompiler.compile(rightExpr);
        DataType common = ExprCompiler.common(leftKey.type(), rightKey.type());
        leftKeys.add(ExprCompiler.coerce(leftKey, common).eval());
        rightKeys.add(ExprCompiler.coerce(rightKey, common).eval());
    }

    /** Whether an expression reads at least one column, and all its columns come unambiguously from one side. */
    private static boolean covers(Scope side, Scope other, Expr expr) {
        int[] columns = {0};
        boolean[] usable = {true};
        Exprs.walk(expr, node -> {
            if (node instanceof Expr.Column(String qualifier, String name)) {
                columns[0]++;
                usable[0] &= side.matches(qualifier, name) == 1 && other.matches(qualifier, name) == 0;
            } else {
                usable[0] &= !NOT_HASHABLE.contains(node.getClass()) && !Aggregates.isAggregate(node);
            }
        });
        return usable[0] && columns[0] > 0;
    }
}
