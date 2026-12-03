package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.StatementKind;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.sql.ast.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A statement ready to be executed any number of times.
 *
 * <p>The plan of a query is kept between executions and built again when a table or an index has been created or
 * dropped since. Other statements are planned at each execution; only their parsing is saved. A plan holds the state of
 * its execution, so a prepared statement serves one execution at a time: it belongs to one session.
 */
public final class Prepared {

    private static final Map<Class<? extends Statement>, StatementKind> KINDS = Map.of(
            Statement.Insert.class, StatementKind.ROWS,
            Statement.Update.class, StatementKind.ROWS,
            Statement.Delete.class, StatementKind.ROWS,
            Statement.Truncate.class, StatementKind.ROWS,
            Statement.Vacuum.class, StatementKind.UTILITY,
            Statement.Explain.class, StatementKind.UTILITY,
            Statement.Show.class, StatementKind.UTILITY);

    private final Executor executor;
    private final Catalog catalog;
    private final Statement statement;
    private final String sql;
    private final int parameterCount;
    private @Nullable Instance idle;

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
     * Tells what the statement does.
     *
     * @return the kind of the statement
     */
    public StatementKind kind() {
        if (statement instanceof Query) {
            return StatementKind.QUERY;
        }
        if (Executor.definesSchema(statement)) {
            return StatementKind.DEFINITION;
        }
        StatementKind kind = KINDS.get(statement.getClass());
        return kind == null ? StatementKind.TRANSACTION : kind;
    }

    /**
     * Tells whether the statement is a query, whose rows are read through {@link #open(ExecContext)}.
     *
     * @return whether it is a query
     */
    public boolean isQuery() {
        return statement instanceof Query;
    }

    /**
     * Executes the statement and collects everything it produces.
     *
     * @param context the parameters and the view of the data to run with
     * @return the rows or the update count it produced
     * @throws MimirException if the statement is invalid or fails
     */
    public Outcome execute(ExecContext context) {
        if (!(statement instanceof Query)) {
            return executor.execute(statement, sql, context);
        }
        try (Cursor cursor = open(context)) {
            List<Object[]> rows = new ArrayList<>();
            for (Object[] row = cursor.next(); row != null; row = cursor.next()) {
                rows.add(row);
            }
            return new Outcome(cursor.names(), cursor.types(), rows, 0);
        }
    }

    /**
     * Starts an execution of a query. The plan kept from earlier executions is used if it is not in use and the schema
     * has not changed; otherwise the query is planned again.
     *
     * @param context the parameters and the view of the data to run with
     * @return the rows, to be closed by the caller
     * @throws MimirException if the query is invalid or fails
     */
    public Cursor open(ExecContext context) {
        Instance instance = idle;
        idle = null;
        if (instance == null || instance.generation != catalog.generation()) {
            long generation = catalog.generation();
            ExprCompiler.Params used = new ExprCompiler.Params();
            instance = new Instance(new Planner(catalog, used).query((Query) statement), used, generation);
        }
        Cursor cursor = new Cursor(this, instance);
        boolean opened = false;
        try {
            Executor.requireParameters(instance.used.count(), context.params());
            instance.used.executing(context);
            instance.plan.root().open(context);
            opened = true;
            return cursor;
        } finally {
            if (!opened) {
                cursor.close();
            }
        }
    }

    private void release(Instance instance) {
        instance.plan.root().close();
        instance.used.reset();
        if (instance.generation == catalog.generation()) {
            idle = instance;
        }
    }

    /** A plan with the state of its compilation: usable by one execution at a time. */
    private static final class Instance {
        private final Plan plan;
        private final ExprCompiler.Params used;
        private final long generation;

        Instance(Plan plan, ExprCompiler.Params used, long generation) {
            this.plan = plan;
            this.used = used;
            this.generation = generation;
        }
    }

    /** The rows of one execution of a query, produced on demand. */
    public static final class Cursor implements AutoCloseable {
        private final Prepared owner;
        private final Instance instance;
        private boolean closed;

        private Cursor(Prepared owner, Instance instance) {
            this.owner = owner;
            this.instance = instance;
        }

        /**
         * Returns the result column names.
         *
         * @return the names
         */
        public List<String> names() {
            return instance.plan.names();
        }

        /**
         * Returns the result column types.
         *
         * @return the types
         */
        public List<DataType> types() {
            return instance.plan.types();
        }

        /**
         * Produces the next row.
         *
         * @return the row, or null when there are no more or the cursor is closed
         * @throws MimirException if computing the row fails
         */
        public Object @Nullable [] next() {
            return closed ? null : instance.plan.root().next();
        }

        /** Releases what the execution holds and gives the plan back for reuse. */
        @Override
        public void close() {
            if (!closed) {
                closed = true;
                owner.release(instance);
            }
        }
    }
}
