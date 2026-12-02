package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Exprs;
import be.imgn.mimir.sql.ast.Query;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Turns a query AST into an operator tree.
 *
 * <p>Binding and planning are a single pass for now: names are resolved and types checked while the operators are
 * built. There is no cost model yet; joins run in the order written.
 */
final class Planner {

    private final Catalog catalog;
    private final ExprCompiler.Params params;
    private final Map<String, Query.Cte> ctes = new HashMap<>();

    private final ExprCompiler.@Nullable Outer outer;

    Planner(Catalog catalog, ExprCompiler.Params params) {
        this(catalog, params, null);
    }

    private Planner(Catalog catalog, ExprCompiler.Params params, ExprCompiler.@Nullable Outer outer) {
        this.catalog = catalog;
        this.params = params;
        this.outer = outer;
    }

    /** A compiler for expressions over a scope, which may hold subqueries and columns of the enclosing query. */
    ExprCompiler compiler(Scope scope) {
        return new ExprCompiler(scope, params).with(this::subquery, outer);
    }

    /** Plans a subquery of an expression: it sees the common table expressions and columns of this query. */
    private Plan subquery(Query query, ExprCompiler.Outer enclosing) {
        Planner planner = new Planner(catalog, params, enclosing);
        planner.ctes.putAll(ctes);
        return planner.query(query);
    }

    Plan query(Query query) {
        for (Query.Cte cte : query.with()) {
            ctes.put(cte.name(), cte);
        }
        Plan plan = query.body() instanceof Query.Select select
                ? select(select, query.orderBy())
                : sortOutput(body(query.body()), query.orderBy());
        if (query.limit() == null && query.offset() == null) {
            return plan;
        }
        Operator limited = new Operators.Limit(plan.root(), count(query.limit()), count(query.offset()));
        return new Plan(limited, plan.names(), plan.types());
    }

    private @Nullable Eval count(@Nullable Expr expr) {
        if (expr == null) {
            return null;
        }
        return ExprCompiler.coerce(compiler(Scope.EMPTY).compile(expr), ExprCompiler.BIGINT)
                .eval();
    }

    private Plan body(Query.Body body) {
        if (body instanceof Query.Select select) {
            return select(select, List.of());
        }
        if (body instanceof Query.Values values) {
            return values(values);
        }
        if (body instanceof Query.Nested nested) {
            return query(nested.query());
        }
        return setOperation((Query.SetOperation) body);
    }

    // ---------------------------------------------------------------- VALUES and set operations

    private Plan values(Query.Values values) {
        int width = values.rows().get(0).size();
        ExprCompiler compiler = compiler(Scope.EMPTY);
        List<List<Typed>> rows = new ArrayList<>();
        DataType[] types = new DataType[width];
        Arrays.fill(types, ExprCompiler.UNKNOWN);
        for (List<Expr> row : values.rows()) {
            if (row.size() != width) {
                throw new MimirException(SqlState.SYNTAX_ERROR, "VALUES lists must all be the same length");
            }
            List<Typed> compiled = new ArrayList<>();
            for (int i = 0; i < width; i++) {
                Typed cell = compiler.compile(row.get(i));
                compiled.add(cell);
                types[i] = ExprCompiler.commonResult(types[i], cell.type());
            }
            rows.add(compiled);
        }
        List<Eval[]> evals = new ArrayList<>();
        for (List<Typed> row : rows) {
            Eval[] cells = new Eval[width];
            for (int i = 0; i < width; i++) {
                boolean keep = types[i].kind() == TypeKind.UNKNOWN;
                cells[i] = keep
                        ? row.get(i).eval()
                        : ExprCompiler.coerce(row.get(i), types[i]).eval();
            }
            evals.add(cells);
        }
        List<String> names = new ArrayList<>();
        for (int i = 1; i <= width; i++) {
            names.add("column" + i);
        }
        return new Plan(new Operators.Rows(evals), names, List.of(types));
    }

    private Plan setOperation(Query.SetOperation operation) {
        Plan left = body(operation.left());
        Plan right = body(operation.right());
        if (left.types().size() != right.types().size()) {
            throw new MimirException(
                    SqlState.SYNTAX_ERROR, "each " + operation.op() + " query must have the same number of columns");
        }
        if (operation.op() == Query.SetOp.UNION) {
            Operator all = new Operators.Concat(left.root(), right.root());
            Operator result = operation.all() ? all : new Operators.Distinct(all, null, false);
            return new Plan(result, left.names(), left.types());
        }
        boolean intersect = operation.op() == Query.SetOp.INTERSECT;
        Operator result = operation.all()
                ? new Operators.PairOff(left.root(), right.root(), intersect)
                : new Operators.Distinct(left.root(), right.root(), intersect);
        return new Plan(result, left.names(), left.types());
    }

    /** Sorts a plan by its own output columns, named or numbered. */
    private Plan sortOutput(Plan plan, List<Query.OrderItem> orderBy) {
        if (orderBy.isEmpty()) {
            return plan;
        }
        Scope scope = plan.scope("");
        ExprCompiler compiler = compiler(scope);
        List<Typed> keys = new ArrayList<>();
        for (Query.OrderItem item : orderBy) {
            Expr expr = item.expr();
            if (expr instanceof Expr.Literal(Long ordinal)) {
                expr = new Expr.Column(
                        null, plan.names().get(ordinal(ordinal, plan.names().size())));
            }
            keys.add(compiler.compile(expr));
        }
        return new Plan(sort(plan.root(), keys, orderBy), plan.names(), plan.types());
    }

    private static int ordinal(long ordinal, int width) {
        if (ordinal < 1 || ordinal > width) {
            throw new MimirException(
                    SqlState.UNDEFINED_COLUMN, "ORDER BY position " + ordinal + " is not in select list");
        }
        return (int) ordinal - 1;
    }

    private static Operator sort(Operator input, List<Typed> keys, List<Query.OrderItem> orderBy) {
        Eval[] evals = new Eval[keys.size()];
        boolean[] descending = new boolean[evals.length];
        boolean[] nullsFirst = new boolean[evals.length];
        for (int i = 0; i < evals.length; i++) {
            Query.OrderItem item = orderBy.get(i);
            evals[i] = keys.get(i).eval();
            descending[i] = item.descending();
            nullsFirst[i] = item.nullsFirst() != null ? item.nullsFirst() : item.descending();
        }
        return new Operators.Sort(input, evals, descending, nullsFirst);
    }

    // ---------------------------------------------------------------- SELECT

    private Plan select(Query.Select select, List<Query.OrderItem> orderBy) {
        Source source = select.from() == null
                ? new Source(new Operators.Rows(List.<Eval[]>of(new Eval[0])), Scope.EMPTY)
                : from(select.from(), select.where());
        Operator op = source.op();
        ExprCompiler compiler = compiler(source.scope());
        if (select.where() != null) {
            op = new Operators.Filter(op, compiler.condition(select.where(), "WHERE"));
        }
        List<Output> outputs = outputs(select.items(), source.scope());
        List<Expr> orderExprs = orderExprs(orderBy, outputs);
        Set<Expr.Call> aggregates = aggregates(outputs, orderExprs, select.having());
        if (!aggregates.isEmpty() || !select.groupBy().isEmpty() || select.having() != null) {
            Grouping grouping = group(op, compiler, select.groupBy(), aggregates);
            op = grouping.op();
            compiler = grouping.compiler();
        }
        if (select.having() != null) {
            op = new Operators.Filter(op, compiler.condition(select.having(), "HAVING"));
        }
        return project(op, compiler, outputs, orderExprs, orderBy, select.distinct());
    }

    private Plan project(
            Operator input,
            ExprCompiler compiler,
            List<Output> outputs,
            List<Expr> orderExprs,
            List<Query.OrderItem> orderBy,
            boolean distinct) {
        List<String> names = new ArrayList<>();
        List<DataType> types = new ArrayList<>();
        Eval[] evals = new Eval[outputs.size()];
        for (int i = 0; i < evals.length; i++) {
            Typed typed = compiler.compile(outputs.get(i).expr());
            if (typed.type().kind() == TypeKind.UNKNOWN && typed.constant()) {
                typed = ExprCompiler.coerce(typed, ExprCompiler.TEXT);
            }
            evals[i] = typed.eval();
            names.add(outputs.get(i).name());
            types.add(typed.type().kind() == TypeKind.UNKNOWN ? ExprCompiler.TEXT : typed.type());
        }
        Operator op = input;
        if (!distinct) {
            if (!orderExprs.isEmpty()) {
                List<Typed> keys = new ArrayList<>();
                for (Expr expr : orderExprs) {
                    keys.add(compiler.compile(expr));
                }
                op = sort(op, keys, orderBy);
            }
            return new Plan(new Operators.Project(op, evals), names, types);
        }
        op = new Operators.Distinct(new Operators.Project(op, evals), null, false);
        if (orderExprs.isEmpty()) {
            return new Plan(op, names, types);
        }
        List<Typed> keys = new ArrayList<>();
        for (Expr expr : orderExprs) {
            keys.add(outputColumn(expr, outputs, types));
        }
        return new Plan(sort(op, keys, orderBy), names, types);
    }

    private static Typed outputColumn(Expr expr, List<Output> outputs, List<DataType> types) {
        for (int i = 0; i < outputs.size(); i++) {
            if (outputs.get(i).expr().equals(expr)) {
                int index = i;
                return new Typed((row, values) -> row[index], types.get(i), false);
            }
        }
        throw new MimirException(
                SqlState.SYNTAX_ERROR, "for SELECT DISTINCT, ORDER BY expressions must appear in select list");
    }

    /** Expands stars and names the select list. */
    private static List<Output> outputs(List<Query.SelectItem> items, Scope scope) {
        List<Output> outputs = new ArrayList<>();
        for (Query.SelectItem item : items) {
            if (item instanceof Query.Output(Expr expr, String alias)) {
                outputs.add(new Output(expr, alias != null ? alias : defaultName(expr)));
            } else {
                expandStar(((Query.Star) item).qualifier(), scope, outputs);
            }
        }
        return outputs;
    }

    private static void expandStar(@Nullable String qualifier, Scope scope, List<Output> outputs) {
        int before = outputs.size();
        for (Scope.Entry entry : scope.entries()) {
            if (qualifier == null || qualifier.equals(entry.qualifier())) {
                outputs.add(new Output(new Expr.Column(entry.qualifier(), entry.name()), entry.name()));
            }
        }
        if (outputs.size() == before) {
            throw new MimirException(
                    SqlState.UNDEFINED_TABLE,
                    qualifier == null
                            ? "SELECT * with no tables specified is not valid"
                            : "missing FROM-clause entry for table \"" + qualifier + "\"");
        }
    }

    private static String defaultName(Expr expr) {
        if (expr instanceof Expr.Column column) {
            return column.name();
        }
        if (expr instanceof Expr.Call call) {
            return call.name();
        }
        return expr instanceof Expr.Cast cast ? defaultName(cast.operand()) : "?column?";
    }

    /** Replaces ordinals and output names in {@code ORDER BY} by the select-list expressions. */
    private static List<Expr> orderExprs(List<Query.OrderItem> orderBy, List<Output> outputs) {
        List<Expr> result = new ArrayList<>();
        for (Query.OrderItem item : orderBy) {
            Expr expr = item.expr();
            if (expr instanceof Expr.Literal(Long ordinal)) {
                expr = outputs.get(ordinal(ordinal, outputs.size())).expr();
            } else if (expr instanceof Expr.Column(String qualifier, String name) && qualifier == null) {
                for (Output output : outputs) {
                    if (output.name().equals(name)) {
                        expr = output.expr();
                        break;
                    }
                }
            }
            result.add(expr);
        }
        return result;
    }

    private static Set<Expr.Call> aggregates(List<Output> outputs, List<Expr> orderExprs, @Nullable Expr having) {
        Set<Expr.Call> found = new LinkedHashSet<>();
        List<Expr> roots = new ArrayList<>(orderExprs);
        for (Output output : outputs) {
            roots.add(output.expr());
        }
        if (having != null) {
            roots.add(having);
        }
        for (Expr root : roots) {
            Exprs.walk(root, expr -> {
                if (Aggregates.isAggregate(expr)) {
                    found.add((Expr.Call) expr);
                }
            });
        }
        return found;
    }

    private Grouping group(Operator input, ExprCompiler compiler, List<Expr> groupBy, Set<Expr.Call> aggregates) {
        Map<Expr, ExprCompiler.Slot> slots = new HashMap<>();
        Eval[] keys = new Eval[groupBy.size()];
        for (int i = 0; i < keys.length; i++) {
            Typed key = compiler.compile(groupBy.get(i));
            keys[i] = key.eval();
            slots.put(groupBy.get(i), new ExprCompiler.Slot(i, key.type()));
        }
        List<Aggregates.Spec> specs = new ArrayList<>();
        for (Expr.Call call : aggregates) {
            Aggregates.Spec spec = Aggregates.create(call, compiler);
            slots.put(call, new ExprCompiler.Slot(keys.length + specs.size(), spec.type()));
            specs.add(spec);
        }
        Operator op = new Operators.Aggregate(input, keys, specs);
        return new Grouping(op, compiler.grouped(slots));
    }

    // ---------------------------------------------------------------- FROM

    /** Plans a {@code FROM} clause; a single table may be read through an index chosen for the condition. */
    private Source from(Query.TableRef ref, @Nullable Expr where) {
        if (ref instanceof Query.Table table) {
            return table(table, where);
        }
        return from(ref);
    }

    private Source from(Query.TableRef ref) {
        if (ref instanceof Query.Table table) {
            return table(table, null);
        }
        if (ref instanceof Query.Derived derived) {
            Plan plan = query(derived.query());
            return new Source(plan.root(), plan.scope(derived.alias()));
        }
        Query.Join join = (Query.Join) ref;
        Source left = from(join.left());
        Source right = from(join.right());
        Scope scope = left.scope().plus(right.scope());
        Eval condition = join.on() == null ? null : compiler(scope).condition(join.on(), "JOIN/ON");
        JoinKeys keys = JoinKeys.of(join.on(), left.scope(), right.scope(), params);
        Operator op = new Operators.Join(left.op(), right.op(), join.kind(), condition, keys.left(), keys.right())
                .widths(left.scope().size(), right.scope().size());
        return new Source(op, scope);
    }

    private Source table(Query.Table ref, @Nullable Expr where) {
        String alias = ref.alias() != null ? ref.alias() : ref.name().name();
        Query.Cte cte = ref.name().schema() == null ? ctes.get(ref.name().name()) : null;
        if (cte != null) {
            Plan plan = renamed(query(cte.query()), cte);
            return new Source(plan.root(), plan.scope(alias));
        }
        Plan system = SystemTables.plan(ref.name(), catalog);
        if (system != null) {
            return new Source(system.root(), system.scope(alias));
        }
        Table table = catalog.requireTable(ref.name());
        RowSource indexed = where == null ? null : IndexChooser.choose(table, alias, where, params);
        return new Source(indexed != null ? indexed : new Operators.SeqScan(table), Scope.of(table, alias));
    }

    /** Gives the leading columns of a common table expression the names of its column list. */
    private static Plan renamed(Plan plan, Query.Cte cte) {
        List<String> columns = cte.columns();
        if (columns.size() > plan.names().size()) {
            throw new MimirException(
                    SqlState.INVALID_COLUMN_REFERENCE,
                    "WITH query \"" + cte.name() + "\" has " + plan.names().size() + " columns available but "
                            + columns.size() + " columns specified");
        }
        List<String> names = new ArrayList<>(columns);
        names.addAll(plan.names().subList(columns.size(), plan.names().size()));
        return new Plan(plan.root(), names, plan.types());
    }

    private record Source(Operator op, Scope scope) {}

    private record Output(Expr expr, String name) {}

    private record Grouping(Operator op, ExprCompiler compiler) {}
}
