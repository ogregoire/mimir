package be.imgn.mimir.catalog;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.sql.ast.ReferentialAction;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.type.Casts;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** Turns the foreign keys declared by a {@code CREATE TABLE} into {@link ForeignKey}s, or says why one cannot be. */
final class ForeignKeys {

    private static final Set<ReferentialAction> CHECKS =
            EnumSet.of(ReferentialAction.NO_ACTION, ReferentialAction.RESTRICT);

    private ForeignKeys() {}

    /**
     * Resolves the foreign keys of a table whose own indexes exist.
     *
     * @param table the referencing table
     * @param declared the keys as declared
     * @param tables finds a table by name, or returns null
     * @throws MimirException if a key names something that does not exist or cannot be enforced
     */
    static List<ForeignKey> resolve(
            Table table, List<Statement.ForeignKey> declared, Function<String, @Nullable Table> tables) {
        List<ForeignKey> keys = new ArrayList<>();
        for (Statement.ForeignKey key : declared) {
            Statement.Reference reference = key.references();
            if (!CHECKS.contains(reference.onDelete()) || !CHECKS.contains(reference.onUpdate())) {
                throw new MimirException(
                        SqlState.FEATURE_NOT_SUPPORTED, "foreign key actions other than NO ACTION and RESTRICT");
            }
            Table referenced = tables.apply(Catalog.localName(reference.table()));
            if (referenced == null) {
                throw new MimirException(
                        SqlState.UNDEFINED_TABLE, "relation \"" + reference.table() + "\" does not exist");
            }
            String name =
                    key.name() != null ? key.name() : table.name() + "_" + String.join("_", key.columns()) + "_fkey";
            int[] columns = positions(table, key.columns());
            Index index = reference.columns().isEmpty()
                    ? primaryKey(referenced, columns.length)
                    : uniqueIndex(referenced, positions(referenced, reference.columns()), columns.length);
            keys.add(new ForeignKey(
                    name,
                    table.name(),
                    inKeyOrder(table, columns, referenced, index, reference, name),
                    index,
                    reference));
        }
        return List.copyOf(keys);
    }

    private static int[] positions(Table table, List<String> names) {
        int[] positions = new int[names.size()];
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < positions.length; i++) {
            String name = names.get(i);
            positions[i] = table.columnIndex(name);
            if (positions[i] < 0) {
                throw new MimirException(
                        SqlState.UNDEFINED_COLUMN,
                        "column \"" + name + "\" referenced in foreign key constraint does not exist");
            }
            if (!seen.add(name)) {
                throw new MimirException(
                        SqlState.DUPLICATE_COLUMN, "column \"" + name + "\" appears twice in a foreign key");
            }
        }
        return positions;
    }

    private static Index primaryKey(Table referenced, int width) {
        for (Index index : referenced.indexes()) {
            if (index.name().equals(referenced.primaryKeyIndex())) {
                requireWidth(index.width(), width);
                return index;
            }
        }
        throw new MimirException(
                SqlState.INVALID_FOREIGN_KEY,
                "there is no primary key for referenced table \"" + referenced.name() + "\"");
    }

    private static Index uniqueIndex(Table referenced, int[] columns, int width) {
        requireWidth(columns.length, width);
        Set<Integer> wanted = new HashSet<>();
        for (int column : columns) {
            wanted.add(column);
        }
        for (Index index : referenced.indexes()) {
            Set<Integer> covered = new HashSet<>();
            for (int i = 0; i < index.width(); i++) {
                covered.add(index.column(i));
            }
            if (index.unique() && covered.equals(wanted)) {
                return index;
            }
        }
        throw new MimirException(
                SqlState.INVALID_FOREIGN_KEY,
                "there is no unique constraint matching given keys for referenced table \"" + referenced.name() + "\"");
    }

    private static void requireWidth(int referenced, int referencing) {
        if (referenced != referencing) {
            throw new MimirException(
                    SqlState.INVALID_FOREIGN_KEY,
                    "number of referencing and referenced columns for foreign key disagree");
        }
    }

    /** Orders the referencing columns as the index orders the columns they are paired with, and checks the types. */
    private static int[] inKeyOrder(
            Table table, int[] columns, Table referenced, Index index, Statement.Reference reference, String name) {
        int[] ordered = new int[columns.length];
        for (int i = 0; i < ordered.length; i++) {
            int target = index.column(i);
            int pair = i;
            if (!reference.columns().isEmpty()) {
                pair = reference
                        .columns()
                        .indexOf(referenced.columns().get(target).name());
            }
            ordered[i] = columns[pair];
            if (Casts.physical(table.types()[ordered[i]].kind()) != Casts.physical(referenced.types()[target].kind())) {
                throw new MimirException(
                        SqlState.DATATYPE_MISMATCH,
                        "foreign key constraint \"" + name + "\" cannot be implemented: columns \""
                                + table.columns().get(ordered[i]).name() + "\" and \""
                                + referenced.columns().get(target).name() + "\" are of incompatible types");
            }
        }
        return ordered;
    }
}
