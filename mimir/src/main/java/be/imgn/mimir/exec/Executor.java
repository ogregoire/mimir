package be.imgn.mimir.exec;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.QualifiedName;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.tx.TxManager;
import be.imgn.mimir.type.KeyCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/** Executes parsed statements against a catalog. Callers serialise writers. */
public final class Executor {

    private static final Map<Class<? extends Statement>, Handler> HANDLERS = Map.ofEntries(
            Map.entry(Query.class, (x, s, sql, c) -> x.prepare(s, sql, 0).execute(c)),
            Map.entry(Statement.Insert.class, (x, s, sql, p) -> x.modify(s, p)),
            Map.entry(Statement.Update.class, (x, s, sql, p) -> x.modify(s, p)),
            Map.entry(Statement.Delete.class, (x, s, sql, p) -> x.modify(s, p)),
            Map.entry(Statement.Truncate.class, (x, s, sql, p) -> x.modify(s, p)),
            Map.entry(Statement.CreateTable.class, (x, s, sql, p) -> x.createTable((Statement.CreateTable) s, sql)),
            Map.entry(Statement.DropTable.class, (x, s, sql, p) -> x.dropTable((Statement.DropTable) s)),
            Map.entry(Statement.CreateIndex.class, (x, s, sql, c) -> x.createIndex((Statement.CreateIndex) s, c)),
            Map.entry(Statement.DropIndex.class, (x, s, sql, p) -> x.dropIndex((Statement.DropIndex) s)),
            Map.entry(Statement.Vacuum.class, (x, s, sql, c) -> x.vacuum((Statement.Vacuum) s)),
            Map.entry(Statement.Explain.class, (x, s, sql, p) -> x.explain((Statement.Explain) s)));
    private static final Set<Class<? extends Statement>> DEFINITIONS = Set.of(
            Statement.CreateTable.class,
            Statement.DropTable.class,
            Statement.CreateIndex.class,
            Statement.DropIndex.class);

    private final Catalog catalog;
    private final TxManager transactions;

    /**
     * Creates an executor.
     *
     * @param catalog the catalog of the database to run statements against
     * @param transactions the transactions of the database
     */
    public Executor(Catalog catalog, TxManager transactions) {
        this.catalog = catalog;
        this.transactions = transactions;
    }

    /** Vacuums the tables in which enough row versions were deleted since they were last vacuumed. */
    public void vacuumDue() {
        for (Table table : catalog.tables()) {
            if (table.vacuumDue()) {
                Vacuum.run(table, transactions);
            }
        }
    }

    private Outcome vacuum(Statement.Vacuum vacuum) {
        if (vacuum.table() != null) {
            Vacuum.run(catalog.requireTable(vacuum.table()), transactions);
        } else {
            for (Table table : catalog.tables()) {
                Vacuum.run(table, transactions);
            }
        }
        return Outcome.count(0);
    }

    /**
     * Tells whether a statement only reads.
     *
     * @param statement a parsed statement
     * @return whether it can run concurrently with other readers
     */
    public static boolean isReadOnly(Statement statement) {
        return statement instanceof Query || statement instanceof Statement.Explain;
    }

    /**
     * Tells whether a statement creates or drops tables or indexes.
     *
     * @param statement a parsed statement
     * @return whether it must run while no other statement does
     */
    public static boolean definesSchema(Statement statement) {
        return DEFINITIONS.contains(statement.getClass());
    }

    /**
     * Executes a statement.
     *
     * @param statement the parsed statement
     * @param sql the text it was parsed from
     * @param context the parameters and the view of the data to run with
     * @return the rows or the update count it produced
     * @throws MimirException if the statement is invalid or fails
     */
    public Outcome execute(Statement statement, String sql, ExecContext context) {
        Handler handler = HANDLERS.get(statement.getClass());
        if (handler == null) {
            throw new MimirException(SqlState.FEATURE_NOT_SUPPORTED, "transaction control is not supported yet");
        }
        return handler.run(this, statement, sql, context);
    }

    /**
     * Prepares a statement for repeated execution.
     *
     * @param statement the parsed statement
     * @param sql the text it was parsed from
     * @param parameterCount the number of parameters the text uses
     * @return the prepared statement, for use by one session
     */
    public Prepared prepare(Statement statement, String sql, int parameterCount) {
        return new Prepared(this, catalog, statement, sql, parameterCount);
    }

    static void requireParameters(int used, Object[] params) {
        if (used > params.length) {
            throw new MimirException(
                    SqlState.UNDEFINED_PARAMETER,
                    "statement uses parameter $" + used + " but only " + params.length + " were supplied");
        }
    }

    private Outcome modify(Statement statement, ExecContext context) {
        Modifier modifier = new Modifier(catalog);
        if (statement instanceof Statement.Insert insert) {
            return modifier.insert(insert, context);
        }
        if (statement instanceof Statement.Update update) {
            return modifier.update(update, context);
        }
        if (statement instanceof Statement.Delete delete) {
            return modifier.delete(delete, context);
        }
        return modifier.truncate((Statement.Truncate) statement, context);
    }

    private Outcome createTable(Statement.CreateTable create, String sql) {
        if (create.ifNotExists() && catalog.table(Catalog.localName(create.name())) != null) {
            return Outcome.count(0);
        }
        Table table = catalog.createTable(create, sql);
        try {
            RowRules.validate(table);
        } catch (MimirException e) {
            catalog.dropTable(table);
            throw e;
        }
        return Outcome.count(0);
    }

    private Outcome dropTable(Statement.DropTable drop) {
        for (QualifiedName name : drop.names()) {
            Table table = catalog.table(Catalog.localName(name));
            if (table != null) {
                catalog.dropTable(table);
            } else if (!drop.ifExists()) {
                throw new MimirException(SqlState.UNDEFINED_TABLE, "table \"" + name + "\" does not exist");
            }
        }
        return Outcome.count(0);
    }

    private Outcome createIndex(Statement.CreateIndex create, ExecContext context) {
        Table table = catalog.requireTable(create.table());
        int[] columns = new int[create.columns().size()];
        boolean[] descending = new boolean[columns.length];
        StringJoiner generated = new StringJoiner("_", table.name() + "_", "_idx");
        for (int i = 0; i < columns.length; i++) {
            Statement.IndexColumn column = create.columns().get(i);
            columns[i] = table.columnIndex(column.name());
            if (columns[i] < 0) {
                throw new MimirException(SqlState.UNDEFINED_COLUMN, "column \"" + column.name() + "\" does not exist");
            }
            requireIndexable(table.types()[columns[i]]);
            descending[i] = column.descending();
            generated.add(column.name());
        }
        String name = create.name() != null ? create.name() : generated.toString();
        if (create.ifNotExists() && catalog.index(name) != null) {
            return Outcome.count(0);
        }
        Index index = catalog.createIndex(name, table, columns, descending, create.unique());
        try {
            TableWriter.scan(table, (tid, row, live) -> TableWriter.index(table, index, row, tid, live, context));
        } catch (MimirException e) {
            catalog.dropIndex(index);
            throw e;
        }
        return Outcome.count(0);
    }

    private static void requireIndexable(DataType type) {
        if (!KeyCodec.supports(type.kind())) {
            throw new MimirException(
                    SqlState.FEATURE_NOT_SUPPORTED, "columns of type " + type.kind() + " cannot be indexed yet");
        }
    }

    private Outcome dropIndex(Statement.DropIndex drop) {
        Index index = catalog.index(Catalog.localName(drop.name()));
        if (index != null) {
            catalog.dropIndex(index);
        } else if (!drop.ifExists()) {
            throw new MimirException(SqlState.UNDEFINED_OBJECT, "index \"" + drop.name() + "\" does not exist");
        }
        return Outcome.count(0);
    }

    private Outcome explain(Statement.Explain explain) {
        if (!(explain.statement() instanceof Query query)) {
            throw new MimirException(SqlState.FEATURE_NOT_SUPPORTED, "EXPLAIN supports queries only");
        }
        StringBuilder text = new StringBuilder();
        new Planner(catalog, new ExprCompiler.Params()).query(query).root().explain(text, 0);
        List<Object[]> rows = new ArrayList<>();
        text.toString().lines().forEach(line -> rows.add(new Object[] {line}));
        return new Outcome(List.of("QUERY PLAN"), List.of(DataType.of(TypeKind.TEXT)), rows, 0);
    }

    @FunctionalInterface
    private interface Handler {
        Outcome run(Executor executor, Statement statement, String sql, ExecContext context);
    }
}
