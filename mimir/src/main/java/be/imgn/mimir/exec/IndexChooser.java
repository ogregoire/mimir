package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.BinaryOp;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Exprs;
import be.imgn.mimir.type.Casts;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Finds an index that narrows a table scan for a {@code WHERE} condition.
 *
 * <p>Only top-level {@code AND}ed comparisons between a column and an expression without columns are used. The index
 * whose leading columns are matched by the most equalities wins; a range on the next column is used when there is one.
 * There is no cost model: any usable index is taken.
 */
final class IndexChooser {

    private static final Map<BinaryOp, BinaryOp> FLIPPED = new EnumMap<>(BinaryOp.class);
    private static final Set<Class<? extends Expr>> NOT_CONSTANT =
            Set.of(Expr.Column.class, Expr.Subquery.class, Expr.Exists.class, Expr.InQuery.class);

    private final Table table;
    private final String qualifier;
    private final ExprCompiler compiler;
    private final Map<Integer, Eval> equal = new HashMap<>();
    private final Map<Integer, Eval> lower = new HashMap<>();
    private final Map<Integer, Eval> upper = new HashMap<>();

    static {
        FLIPPED.put(BinaryOp.EQ, BinaryOp.EQ);
        FLIPPED.put(BinaryOp.LT, BinaryOp.GT);
        FLIPPED.put(BinaryOp.LE, BinaryOp.GE);
        FLIPPED.put(BinaryOp.GT, BinaryOp.LT);
        FLIPPED.put(BinaryOp.GE, BinaryOp.LE);
    }

    private IndexChooser(Table table, String qualifier, ExprCompiler.Params params) {
        this.table = table;
        this.qualifier = qualifier;
        this.compiler = new ExprCompiler(Scope.EMPTY, params);
    }

    /** Returns an index scan for the condition, or null if no index helps. */
    static @Nullable RowSource choose(Table table, String qualifier, Expr where, ExprCompiler.Params params) {
        if (table.indexes().isEmpty()) {
            return null;
        }
        IndexChooser chooser = new IndexChooser(table, qualifier, params);
        chooser.collect(where);
        Index best = null;
        int bestScore = 0;
        for (Index index : table.indexes()) {
            int score = chooser.score(index);
            if (score > bestScore) {
                best = index;
                bestScore = score;
            }
        }
        return best == null ? null : chooser.scan(best);
    }

    private void collect(Expr condition) {
        if (condition instanceof Expr.Binary binary && binary.op() == BinaryOp.AND) {
            collect(binary.left());
            collect(binary.right());
        } else if (condition instanceof Expr.Binary binary && FLIPPED.containsKey(binary.op())) {
            comparison(binary.left(), binary.op(), binary.right());
            comparison(binary.right(), FLIPPED.get(binary.op()), binary.left());
        } else if (condition instanceof Expr.Between between && !between.negated()) {
            comparison(between.operand(), BinaryOp.GE, between.low());
            comparison(between.operand(), BinaryOp.LE, between.high());
        }
    }

    /** Records {@code column op value} if the left side is a column of the table and the right is constant. */
    private void comparison(Expr left, @Nullable BinaryOp op, Expr right) {
        int position = op != null && isConstant(right) ? position(left) : -1;
        if (position < 0) {
            return;
        }
        Typed value = compiler.compile(right);
        TypeKind physical = Casts.physical(table.types()[position].kind());
        TypeKind kind = value.type().kind();
        if (kind != TypeKind.UNKNOWN && Casts.physical(kind) != physical) {
            return;
        }
        Eval eval = ExprCompiler.coerce(value, DataType.of(physical)).eval();
        Map<Integer, Eval> target = op == BinaryOp.EQ ? equal : op == BinaryOp.GT || op == BinaryOp.GE ? lower : upper;
        target.putIfAbsent(position, eval);
    }

    /** The position of the table column an expression names, or -1 if it is anything else. */
    private int position(Expr expr) {
        if (expr instanceof Expr.Column column
                && (column.qualifier() == null || qualifier.equals(column.qualifier()))) {
            return table.columnIndex(column.name());
        }
        return -1;
    }

    private static boolean isConstant(Expr expr) {
        boolean[] constant = {true};
        Exprs.walk(
                expr, node -> constant[0] &= !NOT_CONSTANT.contains(node.getClass()) && !Aggregates.isAggregate(node));
        return constant[0];
    }

    private int prefixLength(Index index) {
        int length = 0;
        while (length < index.width() && equal.containsKey(index.column(length))) {
            length++;
        }
        return length;
    }

    /** Two points per equality on a leading column, one for a range on the column after them. */
    private int score(Index index) {
        int length = prefixLength(index);
        boolean range = length < index.width()
                && (lower.containsKey(index.column(length)) || upper.containsKey(index.column(length)));
        return 2 * length + (range ? 1 : 0);
    }

    private RowSource scan(Index index) {
        int length = prefixLength(index);
        Eval[] prefix = new Eval[length];
        for (int i = 0; i < length; i++) {
            prefix[i] = equal.get(index.column(i));
        }
        Eval from = null;
        Eval to = null;
        if (length < index.width()) {
            boolean descending = index.descending(length);
            int column = index.column(length);
            from = descending ? upper.get(column) : lower.get(column);
            to = descending ? lower.get(column) : upper.get(column);
        }
        return new IndexScan(table, index, prefix, from, to);
    }
}
