package be.imgn.mimir.exec;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.sql.ast.Statement;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A statement ready to be executed any number of times.
 *
 * <p>The plan of a query is kept between executions and built again when a table or an index has been created or
 * dropped since. Other statements are planned at each execution; only their parsing is saved. A plan holds the state of
 * its execution, so a prepared statement serves one execution at a time: it belongs to one session.
 */
public final class Prepared {

    private final Executor executor;
    private final Catalog catalog;
    private final Statement statement;
    private final String sql;
    private final int parameterCount;
    private @Nullable Plan plan;
    private ExprCompiler.Params used = new ExprCompiler.Params();
    private long generation;

    Prepared(Executor executor, Catalog catalog, Statement statement, String sql, int parameterCount) {
        this.executor = executor;
        this.catalog = catalog;
        this.statement = statement;
        this.sql = sql;
        this.parameterCount = parameterCount;
    }

    /**
     * Returns the number of parameters the statement takes.
     *
     * @return the highest parameter index the statement uses
     */
    public int parameterCount() {
        return parameterCount;
    }

    /**
     * Tells whether the statement only reads.
     *
     * @return whether it can run concurrently with other readers
     */
    public boolean readOnly() {
        return Executor.isReadOnly(statement);
    }

    /**
     * Returns the parsed statement.
     *
     * @return the statement
     */
    public Statement statement() {
        return statement;
    }

    /**
     * Tells whether the statement creates or drops tables or indexes.
     *
     * @return whether it must run alone
     */
    public boolean definesSchema() {
        return Executor.definesSchema(statement);
    }

    /**
     * Executes the statement.
     *
     * @param context the parameters and the view of the data to run with
     * @return the rows or the update count it produced
     * @throws MimirException if the statement is invalid or fails
     */
    public Outcome execute(ExecContext context) {
        return statement instanceof Query query ? run(query, context) : executor.execute(statement, sql, context);
    }

    private Outcome run(Query query, ExecContext context) {
        Plan current = plan;
        if (current == null || generation != catalog.generation()) {
            generation = catalog.generation();
            used = new ExprCompiler.Params();
            current = new Planner(catalog, used).query(query);
            plan = current;
        }
        Executor.requireParameters(used.count(), context.params());
        used.executing(context);
        List<Object[]> rows = new ArrayList<>();
        Operator root = current.root();
        try {
            root.open(context);
            for (Object[] row = root.next(); row != null; row = root.next()) {
                rows.add(row);
            }
        } finally {
            root.close();
            used.reset();
        }
        return new Outcome(current.names(), current.types(), rows, 0);
    }
}
