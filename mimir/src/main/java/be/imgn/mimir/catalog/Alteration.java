package be.imgn.mimir.catalog;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.Exprs;
import be.imgn.mimir.sql.ast.QualifiedName;
import be.imgn.mimir.sql.ast.Statement;
import be.imgn.mimir.type.Casts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * What an {@code ALTER TABLE} makes of a table: its new definition, the new definitions of the tables whose foreign
 * keys name what was renamed or lose what they depended on, and what must be checked in the rows that exist.
 *
 * <p>Nothing is changed here. The actions are applied in order to a copy of the definition, and the rules about what
 * depends on what are enforced on the way.
 */
public final class Alteration {

    private static final Map<Class<? extends Statement.AlterAction>, BiConsumer<Alteration, Statement.AlterAction>>
            ACTIONS = Map.of(
                    Statement.RenameTable.class, (a, s) -> a.renameTable((Statement.RenameTable) s),
                    Statement.RenameColumn.class, (a, s) -> a.renameColumn((Statement.RenameColumn) s),
                    Statement.RenameConstraint.class, (a, s) -> a.renameConstraint((Statement.RenameConstraint) s),
                    Statement.SetDefault.class, (a, s) -> a.setDefault((Statement.SetDefault) s),
                    Statement.SetNotNull.class, (a, s) -> a.setNotNull((Statement.SetNotNull) s),
                    Statement.AddConstraint.class, (a, s) -> a.addConstraint((Statement.AddConstraint) s),
                    Statement.DropConstraint.class, (a, s) -> a.dropConstraint((Statement.DropConstraint) s),
                    Statement.AddColumn.class, (a, s) -> a.addColumn((Statement.AddColumn) s),
                    Statement.DropColumn.class, (a, s) -> a.dropColumn((Statement.DropColumn) s),
                    Statement.AlterType.class, (a, s) -> a.alterType((Statement.AlterType) s));

    private static final Statement.TableConstraint DROPPED = new Statement.Check("", new Expr.Literal(null));

    private final Catalog catalog;
    private final Table table;
    private final List<Statement.ColumnDef> columns;
    private final List<Statement.TableConstraint> constraints;
    private final Map<String, Statement.CreateTable> others = new LinkedHashMap<>();
    private final Map<String, String> renamedIndexes = new HashMap<>();
    private final List<Source> sources = new ArrayList<>();
    private boolean copy;
    private String name;
    private boolean validate;
    private boolean references;

    private Alteration(Catalog catalog, Table table) {
        this.catalog = catalog;
        this.table = table;
        this.name = table.name();
        this.columns = new ArrayList<>(table.definition().columns());
        this.constraints = new ArrayList<>(table.definition().constraints());
        for (int i = 0; i < columns.size(); i++) {
            sources.add(new Source(i, false, null));
        }
    }

    /**
     * Works out what a list of actions makes of a table.
     *
     * @param catalog the catalog the table belongs to
     * @param table the table to alter
     * @param actions the actions, applied in order
     * @return the outcome, to be handed to {@link Catalog#alter}
     * @throws MimirException if an action names something that does not exist, a name that is taken, or would break
     *     what depends on the table
     */
    public static Alteration of(Catalog catalog, Table table, List<Statement.AlterAction> actions) {
        Alteration alteration = new Alteration(catalog, table);
        for (Statement.AlterAction action : actions) {
            Objects.requireNonNull(ACTIONS.get(action.getClass())).accept(alteration, action);
        }
        return alteration;
    }

    /**
     * Returns the new definition of the table, under its new name if it was renamed.
     *
     * @return the definition
     */
    public Statement.CreateTable definition() {
        QualifiedName qualified = new QualifiedName(table.definition().name().schema(), name);
        return new Statement.CreateTable(
                qualified,
                false,
                List.copyOf(columns),
                List.copyOf(constraints),
                table.definition().position());
    }

    /**
     * Returns the new definitions of the other tables the alteration touches.
     *
     * @return the definitions by table name
     */
    public Map<String, Statement.CreateTable> others() {
        return others;
    }

    /**
     * Returns the name an index has after the alteration.
     *
     * @param index the name of an index of the table
     * @return its new name if the constraint it enforces was renamed, otherwise the same name
     */
    public String indexName(String index) {
        return renamedIndexes.getOrDefault(index, index);
    }

    /**
     * Tells whether the rows that exist must be checked against the table's rules: a column that no longer takes nulls,
     * or a new check.
     *
     * @return whether to validate the rows
     */
    public boolean validate() {
        return validate;
    }

    /**
     * Tells whether the rows that exist must be checked against a new foreign key.
     *
     * @return whether to look up what the rows reference
     */
    public boolean references() {
        return references;
    }

    /**
     * Tells whether the stored columns change, so that the rows must be written again in a new heap.
     *
     * @return whether to copy the table
     */
    public boolean copy() {
        return copy;
    }

    /**
     * Returns where the value of each column of the altered table comes from.
     *
     * @return one source per column, in the order of the new definition
     */
    public List<Source> sources() {
        return List.copyOf(sources);
    }

    // ---------------------------------------------------------------- stored columns

    private void addColumn(Statement.AddColumn add) {
        Statement.ColumnDef column = add.column();
        if (find(column.name()) >= 0) {
            if (add.ifNotExists()) {
                return;
            }
            throw new MimirException(
                    SqlState.DUPLICATE_COLUMN,
                    "column \"" + column.name() + "\" of relation \"" + name + "\" already exists");
        }
        columns.add(column);
        sources.add(new Source(-1, false, null));
        Statement.CreateTable canonical = TableDefinition.of(name, definition()).canonical();
        columns.clear();
        columns.addAll(canonical.columns());
        constraints.clear();
        constraints.addAll(canonical.constraints());
        copy = true;
        references |= column.references() != null;
    }

    private void dropColumn(Statement.DropColumn drop) {
        int position = find(drop.column());
        if (position < 0 && drop.ifExists()) {
            return;
        }
        position(drop.column());
        if (columns.size() == 1) {
            throw new MimirException(SqlState.FEATURE_NOT_SUPPORTED, "a table cannot lose its only column");
        }
        for (Statement.TableConstraint constraint : List.copyOf(constraints)) {
            if (uses(constraint, drop.column())) {
                dropWithColumn(constraint, drop);
            }
        }
        columns.remove(position);
        sources.remove(position);
        copy = true;
    }

    private static boolean uses(Statement.TableConstraint constraint, String column) {
        return switch (constraint) {
            case Statement.PrimaryKey key -> key.columns().contains(column);
            case Statement.Unique key -> key.columns().contains(column);
            case Statement.ForeignKey key -> key.columns().contains(column);
            case Statement.Check check -> {
                boolean[] found = {false};
                Exprs.walk(
                        check.condition(),
                        e -> found[0] |= e instanceof Expr.Column c && c.name().equals(column));
                yield found[0];
            }
        };
    }

    /** Removes a constraint whose column goes; what depends on it must go too, which needs CASCADE. */
    private void dropWithColumn(Statement.TableConstraint constraint, Statement.DropColumn drop) {
        if (constraint instanceof Statement.Check check && !drop.cascade()) {
            throw new MimirException(
                    SqlState.DEPENDENT_OBJECTS_STILL_EXIST,
                    "cannot drop column \"" + drop.column() + "\" of table \"" + name + "\" because constraint \""
                            + check.name() + "\" depends on it");
        }
        constraints.remove(constraint);
        String what = "column " + drop.column();
        if (constraint instanceof Statement.PrimaryKey key) {
            dropDependents(key.columns(), true, drop.cascade(), what);
        } else if (constraint instanceof Statement.Unique key) {
            dropDependents(key.columns(), false, drop.cascade(), what);
        }
    }

    private void alterType(Statement.AlterType change) {
        int position = position(change.column());
        Statement.ColumnDef column = columns.get(position);
        if (column.identity() && Casts.physical(change.type().kind()) != TypeKind.BIGINT) {
            throw new MimirException(
                    SqlState.INVALID_TABLE_DEFINITION,
                    "identity column \"" + column.name() + "\" must stay of an integer type");
        }
        columns.set(
                position,
                new Statement.ColumnDef(
                        column.name(),
                        change.type(),
                        column.notNull(),
                        false,
                        false,
                        column.identity(),
                        column.defaultValue(),
                        column.defaultText(),
                        null,
                        null));
        Source source = sources.get(position);
        if (source.from() >= 0) {
            sources.set(position, new Source(source.from(), true, change.using()));
        }
        copy = true;
    }

    // ---------------------------------------------------------------- renames

    private void renameTable(Statement.RenameTable rename) {
        catalog.requireFree(rename.name());
        String old = name;
        forEachForeignKey((key, self) -> key.references().table().name().equals(old)
                ? withReference(key, rename.name(), key.references().columns())
                : key);
        name = rename.name();
    }

    private void renameColumn(Statement.RenameColumn rename) {
        int position = position(rename.from());
        if (find(rename.to()) >= 0) {
            throw new MimirException(
                    SqlState.DUPLICATE_COLUMN,
                    "column \"" + rename.to() + "\" of relation \"" + name + "\" already exists");
        }
        Statement.ColumnDef column = columns.get(position);
        columns.set(
                position, column(column, rename.to(), column.notNull(), column.defaultValue(), column.defaultText()));
        UnaryOperator<List<String>> renamed = names -> replaced(names, rename.from(), rename.to());
        constraints.replaceAll(constraint -> switch (constraint) {
            case Statement.PrimaryKey key -> new Statement.PrimaryKey(key.name(), renamed.apply(key.columns()));
            case Statement.Unique key -> new Statement.Unique(key.name(), renamed.apply(key.columns()));
            case Statement.Check check ->
                new Statement.Check(check.name(), renamedIn(check.condition(), rename.from(), rename.to()));
            case Statement.ForeignKey key ->
                new Statement.ForeignKey(key.name(), renamed.apply(key.columns()), key.references());
        });
        forEachForeignKey((key, self) -> key.references().table().name().equals(name)
                ? withReference(key, name, renamed.apply(key.references().columns()))
                : key);
    }

    private void renameConstraint(Statement.RenameConstraint rename) {
        int position = constraint(rename.from());
        if (position < 0) {
            throw missingConstraint(rename.from());
        }
        if (constraint(rename.to()) >= 0) {
            throw new MimirException(
                    SqlState.DUPLICATE_OBJECT,
                    "constraint \"" + rename.to() + "\" for relation \"" + name + "\" already exists");
        }
        Statement.TableConstraint renamed = switch (constraints.get(position)) {
            case Statement.PrimaryKey key -> new Statement.PrimaryKey(rename.to(), key.columns());
            case Statement.Unique key -> new Statement.Unique(rename.to(), key.columns());
            case Statement.Check check -> new Statement.Check(rename.to(), check.condition());
            case Statement.ForeignKey key -> new Statement.ForeignKey(rename.to(), key.columns(), key.references());
        };
        if (renamed instanceof Statement.PrimaryKey || renamed instanceof Statement.Unique) {
            catalog.requireFree(rename.to());
            String original = rename.from();
            for (Map.Entry<String, String> entry : renamedIndexes.entrySet()) {
                original = entry.getValue().equals(rename.from()) ? entry.getKey() : original;
            }
            renamedIndexes.put(original, rename.to());
        }
        constraints.set(position, renamed);
    }

    // ---------------------------------------------------------------- columns

    private void setDefault(Statement.SetDefault change) {
        int position = position(change.column());
        Statement.ColumnDef column = columns.get(position);
        columns.set(position, column(column, column.name(), column.notNull(), change.value(), change.text()));
    }

    private void setNotNull(Statement.SetNotNull change) {
        int position = position(change.column());
        Statement.ColumnDef column = columns.get(position);
        if (!change.notNull() && (column.identity() || inPrimaryKey(column.name()))) {
            throw new MimirException(
                    SqlState.INVALID_TABLE_DEFINITION,
                    "column \"" + column.name() + "\" is "
                            + (column.identity() ? "an identity column" : "in a primary key"));
        }
        validate |= change.notNull() && !column.notNull();
        columns.set(
                position, column(column, column.name(), change.notNull(), column.defaultValue(), column.defaultText()));
    }

    // ---------------------------------------------------------------- constraints

    private void addConstraint(Statement.AddConstraint add) {
        Statement.TableConstraint constraint = add.constraint();
        if (constraint instanceof Statement.PrimaryKey key) {
            key.columns().forEach(this::position);
            validate = true;
        }
        validate |= constraint instanceof Statement.Check;
        references |= constraint instanceof Statement.ForeignKey;
        constraints.add(constraint);
    }

    private void dropConstraint(Statement.DropConstraint drop) {
        int position = constraint(drop.name());
        if (position < 0) {
            if (drop.ifExists()) {
                return;
            }
            throw missingConstraint(drop.name());
        }
        Statement.TableConstraint dropped = constraints.remove(position);
        if (dropped instanceof Statement.PrimaryKey key) {
            dropDependents(key.columns(), true, drop.cascade(), drop.name());
        } else if (dropped instanceof Statement.Unique key) {
            dropDependents(key.columns(), false, drop.cascade(), drop.name());
        }
    }

    /** Removes the foreign keys that reference a key that goes, or fails if there are some and they must stay. */
    private void dropDependents(List<String> keyColumns, boolean primary, boolean cascade, String what) {
        forEachForeignKey((key, self) -> {
            Statement.Reference reference = key.references();
            boolean onKey = reference.columns().isEmpty()
                    ? primary
                    : new HashSet<>(reference.columns()).equals(new HashSet<>(keyColumns));
            if (!reference.table().name().equals(name) || !onKey) {
                return key;
            }
            if (!cascade) {
                throw new MimirException(
                        SqlState.DEPENDENT_OBJECTS_STILL_EXIST,
                        "cannot drop \"" + what + "\" of table \"" + name + "\" because constraint \"" + key.name()
                                + "\" depends on it");
            }
            return null;
        });
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Passes every foreign key of every table through a function that returns it, changed or not, or null to drop it.
     * The second argument tells whether the key belongs to the table being altered.
     */
    private void forEachForeignKey(ForeignKeyChange change) {
        constraints.replaceAll(constraint -> constraint instanceof Statement.ForeignKey key
                ? keep(change.apply(key, true), constraint)
                : constraint);
        constraints.removeIf(constraint -> constraint.equals(DROPPED));
        for (Table other : catalog.tables()) {
            if (other == table) {
                continue;
            }
            Statement.CreateTable definition = others.getOrDefault(other.name(), other.definition());
            List<Statement.TableConstraint> changed = new ArrayList<>(definition.constraints());
            changed.replaceAll(constraint -> constraint instanceof Statement.ForeignKey key
                    ? keep(change.apply(key, false), constraint)
                    : constraint);
            changed.removeIf(constraint -> constraint.equals(DROPPED));
            if (!changed.equals(definition.constraints())) {
                others.put(
                        other.name(),
                        new Statement.CreateTable(
                                definition.name(), false, definition.columns(), changed, definition.position()));
            }
        }
    }

    private static Statement.TableConstraint keep(
            Statement.@Nullable ForeignKey changed, Statement.TableConstraint was) {
        if (changed == null) {
            return DROPPED;
        }
        return changed.equals(was) ? was : changed;
    }

    private static Statement.ForeignKey withReference(Statement.ForeignKey key, String table, List<String> columns) {
        Statement.Reference old = key.references();
        return new Statement.ForeignKey(
                key.name(),
                key.columns(),
                new Statement.Reference(
                        new QualifiedName(old.table().schema(), table), columns, old.onDelete(), old.onUpdate()));
    }

    private static Statement.ColumnDef column(
            Statement.ColumnDef column,
            String name,
            boolean notNull,
            @Nullable Expr defaultValue,
            @Nullable String defaultText) {
        return new Statement.ColumnDef(
                name, column.type(), notNull, false, false, column.identity(), defaultValue, defaultText, null, null);
    }

    private static List<String> replaced(List<String> names, String from, String to) {
        List<String> result = new ArrayList<>(names);
        result.replaceAll(each -> each.equals(from) ? to : each);
        return result;
    }

    private Expr renamedIn(Expr expr, String from, String to) {
        return Exprs.map(
                expr,
                leaf -> leaf instanceof Expr.Column(String qualifier, String column)
                                && column.equals(from)
                                && (qualifier == null || qualifier.equals(name))
                        ? new Expr.Column(qualifier, to)
                        : leaf);
    }

    private boolean inPrimaryKey(String column) {
        for (Statement.TableConstraint constraint : constraints) {
            if (constraint instanceof Statement.PrimaryKey key && key.columns().contains(column)) {
                return true;
            }
        }
        return false;
    }

    private int find(String column) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).name().equals(column)) {
                return i;
            }
        }
        return -1;
    }

    private int position(String column) {
        int position = find(column);
        if (position < 0) {
            throw new MimirException(
                    SqlState.UNDEFINED_COLUMN, "column \"" + column + "\" of relation \"" + name + "\" does not exist");
        }
        return position;
    }

    private int constraint(String wanted) {
        for (int i = 0; i < constraints.size(); i++) {
            String given = switch (constraints.get(i)) {
                case Statement.PrimaryKey key -> key.name();
                case Statement.Unique key -> key.name();
                case Statement.Check check -> check.name();
                case Statement.ForeignKey key -> key.name();
            };
            if (wanted.equals(given)) {
                return i;
            }
        }
        return -1;
    }

    private MimirException missingConstraint(String constraint) {
        return new MimirException(
                SqlState.UNDEFINED_OBJECT,
                "constraint \"" + constraint + "\" of relation \"" + name + "\" does not exist");
    }

    /**
     * Where the value of a column of the altered table comes from.
     *
     * @param from the position of the column in the table as it was, or -1 for a new column, which gets its default
     * @param converted whether the value must be brought to another type
     * @param using computes the new value from the row as it was, or null to cast the old value
     */
    public record Source(
            int from, boolean converted, @Nullable Expr using) {}

    /** Changes a foreign key, keeps it, or drops it. */
    @FunctionalInterface
    private interface ForeignKeyChange {
        Statement.@Nullable ForeignKey apply(Statement.ForeignKey key, boolean self);
    }
}
