package be.imgn.mimir.exec;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Column;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.type.Casts;
import java.util.List;

/** Brings a candidate row to its table's column types and enforces NOT NULL and CHECK. */
final class RowRules {

    private final Table table;
    private final Eval[] checks;

    RowRules(Table table, ExprCompiler.Params params) {
        this.table = table;
        ExprCompiler compiler = new ExprCompiler(Scope.of(table, table.name()), params);
        List<Expr> conditions = table.checks();
        checks = new Eval[conditions.size()];
        for (int i = 0; i < checks.length; i++) {
            checks[i] = compiler.condition(conditions.get(i), "CHECK");
        }
    }

    /** Checks that the constraints and defaults of a new table are well-formed. */
    static void validate(Table table) {
        ExprCompiler.Params params = new ExprCompiler.Params();
        RowRules rules = new RowRules(table, params);
        ExprCompiler compiler = new ExprCompiler(Scope.EMPTY, params);
        for (Column column : table.columns()) {
            if (column.defaultValue() != null) {
                ExprCompiler.coerce(compiler.compile(column.defaultValue()), column.type());
            }
        }
        if (params.count() > 0 || rules.checks.length > table.checks().size()) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "parameters are not allowed in a table definition");
        }
    }

    /** Converts the values in place and validates the row. */
    void apply(Object[] row, Object[] params) {
        List<Column> columns = table.columns();
        for (int i = 0; i < row.length; i++) {
            Column column = columns.get(i);
            if (row[i] != null) {
                row[i] = Casts.cast(row[i], column.type());
            } else if (column.notNull()) {
                throw new MimirException(
                        SqlState.NOT_NULL_VIOLATION,
                        "null value in column \"" + column.name() + "\" of relation \"" + table.name()
                                + "\" violates not-null constraint");
            }
        }
        for (Eval check : checks) {
            if (Boolean.FALSE.equals(check.eval(row, params))) {
                throw new MimirException(
                        SqlState.CHECK_VIOLATION,
                        "new row for relation \"" + table.name() + "\" violates check constraint");
            }
        }
    }
}
