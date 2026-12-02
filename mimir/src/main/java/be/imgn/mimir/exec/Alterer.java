package be.imgn.mimir.exec;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.catalog.Alteration;
import be.imgn.mimir.catalog.Catalog;
import be.imgn.mimir.catalog.Index;
import be.imgn.mimir.catalog.Table;
import be.imgn.mimir.sql.ast.Statement;

/**
 * Executes {@code ALTER TABLE}: has the catalog replace the table by its altered self, then fills the indexes that are
 * new and checks the rows that exist against the rules that are new.
 *
 * <p>It runs alone, like every definition. Whatever fails, the transaction's rollback puts the table back.
 */
final class Alterer {

    private static final Object[] NO_VALUES = new Object[0];

    private Alterer() {}

    static Outcome run(Catalog catalog, Statement.AlterTable alter, ExecContext context) {
        Table table = catalog.table(Catalog.localName(alter.name()));
        if (table == null) {
            if (alter.ifExists()) {
                return Outcome.count(0);
            }
            throw new MimirException(SqlState.UNDEFINED_TABLE, "relation \"" + alter.name() + "\" does not exist");
        }
        Alteration change = Alteration.of(catalog, table, alter.actions());
        int[] unmoved = new int[table.columns().size()];
        for (int i = 0; i < unmoved.length; i++) {
            unmoved[i] = i;
        }
        Catalog.Altered altered = catalog.alter(table, change, table.heap(), unmoved, context.transaction());
        Table now = altered.table();
        RowRules.validate(now);
        catalog.foreignKeys(now);
        for (Index index : altered.empty()) {
            TableWriter.scan(now, (tid, row, live) -> TableWriter.index(now, index, row, tid, live, context));
        }
        if (change.validate() || change.references()) {
            check(catalog, now, change.references(), context);
        }
        return Outcome.count(0);
    }

    /** Holds the rows nobody deleted against the table's rules and, if asked, against its foreign keys. */
    private static void check(Catalog catalog, Table table, boolean references, ExecContext context) {
        RowRules rules = new RowRules(table, new ExprCompiler.Params());
        Referential referential = new Referential(catalog);
        TableWriter.scan(table, (tid, row, live) -> {
            if (live) {
                rules.apply(row.clone(), NO_VALUES);
                if (references) {
                    referential.written(table, null, row, context);
                }
            }
        });
        referential.finish(context);
    }
}
