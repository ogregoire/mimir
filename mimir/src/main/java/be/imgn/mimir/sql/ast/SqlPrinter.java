package be.imgn.mimir.sql.ast;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.TypeKind;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

/**
 * Writes definitions back as SQL that parses to the same tree: every identifier quoted, every operation in parentheses.
 * A table's definition is stored this way once it has been altered.
 *
 * <p>Only what a definition can hold is printed: expressions without subqueries or parameters.
 */
public final class SqlPrinter {

    private static final Map<TypeKind, String> TYPES = new EnumMap<>(TypeKind.class);
    private static final Map<Class<? extends Expr>, BiConsumer<StringBuilder, Expr>> PRINTERS = new HashMap<>();
    private static final Map<Class<?>, String> CONSTRAINTS = Map.of(
            Statement.PrimaryKey.class, "PRIMARY KEY ",
            Statement.Unique.class, "UNIQUE ",
            Statement.ForeignKey.class, "FOREIGN KEY ");

    static {
        TYPES.put(TypeKind.BOOLEAN, "boolean");
        TYPES.put(TypeKind.SMALLINT, "smallint");
        TYPES.put(TypeKind.INTEGER, "integer");
        TYPES.put(TypeKind.BIGINT, "bigint");
        TYPES.put(TypeKind.REAL, "real");
        TYPES.put(TypeKind.DOUBLE, "float8");
        TYPES.put(TypeKind.NUMERIC, "numeric");
        TYPES.put(TypeKind.TEXT, "text");
        TYPES.put(TypeKind.BYTEA, "bytea");
        TYPES.put(TypeKind.DATE, "date");
        TYPES.put(TypeKind.TIME, "time");
        TYPES.put(TypeKind.TIMESTAMP, "timestamp");
        TYPES.put(TypeKind.TIMESTAMPTZ, "timestamptz");
        TYPES.put(TypeKind.UUID, "uuid");
        PRINTERS.put(Expr.Literal.class, (out, e) -> literal(out, ((Expr.Literal) e).value()));
        PRINTERS.put(Expr.Column.class, (out, e) -> columnRef(out, (Expr.Column) e));
        PRINTERS.put(Expr.Negate.class, (out, e) -> unary(out, "-", ((Expr.Negate) e).operand()));
        PRINTERS.put(Expr.Not.class, (out, e) -> unary(out, "NOT ", ((Expr.Not) e).operand()));
        PRINTERS.put(Expr.Binary.class, (out, e) -> binary(out, (Expr.Binary) e));
        PRINTERS.put(Expr.IsNull.class, (out, e) -> isNull(out, (Expr.IsNull) e));
        PRINTERS.put(Expr.Between.class, (out, e) -> between(out, (Expr.Between) e));
        PRINTERS.put(Expr.InList.class, (out, e) -> inList(out, (Expr.InList) e));
        PRINTERS.put(Expr.Like.class, (out, e) -> like(out, (Expr.Like) e));
        PRINTERS.put(Expr.Case.class, (out, e) -> caseOf(out, (Expr.Case) e));
        PRINTERS.put(Expr.Cast.class, (out, e) -> cast(out, (Expr.Cast) e));
        PRINTERS.put(Expr.Call.class, (out, e) -> call(out, (Expr.Call) e));
    }

    private SqlPrinter() {}

    /**
     * Writes an identifier so that it is read back exactly.
     *
     * @param name the identifier
     * @return the identifier in double quotes
     */
    public static String quote(String name) {
        return '"' + name.replace("\"", "\"\"") + '"';
    }

    /**
     * Writes a type.
     *
     * @param type the type
     * @return its SQL name with its length or precision
     */
    public static String type(DataType type) {
        String name = type.kind() == TypeKind.TEXT && type.precision() != DataType.UNLIMITED
                ? "varchar"
                : TYPES.getOrDefault(type.kind(), "text");
        if (type.precision() == DataType.UNLIMITED) {
            return name;
        }
        return type.scale() == 0
                ? name + "(" + type.precision() + ")"
                : name + "(" + type.precision() + ", " + type.scale() + ")";
    }

    /**
     * Writes an expression.
     *
     * @param expr the expression
     * @return SQL that parses to an equal expression
     * @throws MimirException if the expression holds a subquery or a parameter
     */
    public static String expr(Expr expr) {
        StringBuilder out = new StringBuilder();
        print(out, expr);
        return out.toString();
    }

    /**
     * Writes a table definition.
     *
     * @param table the definition
     * @return a {@code CREATE TABLE} statement that parses to an equal definition
     * @throws MimirException if an expression of the definition holds a subquery or a parameter
     */
    public static String createTable(Statement.CreateTable table) {
        StringBuilder out = new StringBuilder("CREATE TABLE ");
        out.append(quote(table.name().name())).append(" (");
        String separator = "";
        for (Statement.ColumnDef column : table.columns()) {
            out.append(separator);
            columnDef(out, column);
            separator = ", ";
        }
        for (Statement.TableConstraint constraint : table.constraints()) {
            out.append(separator);
            constraint(out, constraint);
            separator = ", ";
        }
        return out.append(')').toString();
    }

    private static void columnDef(StringBuilder out, Statement.ColumnDef column) {
        out.append(quote(column.name())).append(' ').append(type(column.type()));
        out.append(column.identity() ? " GENERATED BY DEFAULT AS IDENTITY" : "");
        out.append(column.notNull() ? " NOT NULL" : "");
        out.append(column.primaryKey() ? " PRIMARY KEY" : "");
        out.append(column.unique() ? " UNIQUE" : "");
        if (column.check() != null) {
            out.append(" CHECK (");
            print(out, column.check());
            out.append(')');
        }
        if (column.references() != null) {
            out.append(" REFERENCES ");
            reference(out, column.references());
        }
        if (column.defaultValue() != null) {
            out.append(" DEFAULT ");
            print(out, column.defaultValue());
        }
    }

    private static void constraint(StringBuilder out, Statement.TableConstraint constraint) {
        if (constraint instanceof Statement.Check check) {
            name(out, check.name());
            out.append("CHECK (");
            print(out, check.condition());
            out.append(')');
        } else if (constraint instanceof Statement.ForeignKey key) {
            name(out, key.name());
            out.append(CONSTRAINTS.get(Statement.ForeignKey.class));
            names(out, key.columns());
            out.append(" REFERENCES ");
            reference(out, key.references());
        } else {
            boolean primary = constraint instanceof Statement.PrimaryKey;
            name(out, primary ? ((Statement.PrimaryKey) constraint).name() : ((Statement.Unique) constraint).name());
            out.append(CONSTRAINTS.get(constraint.getClass()));
            names(
                    out,
                    primary
                            ? ((Statement.PrimaryKey) constraint).columns()
                            : ((Statement.Unique) constraint).columns());
        }
    }

    private static void name(StringBuilder out, @Nullable String name) {
        if (name != null) {
            out.append("CONSTRAINT ").append(quote(name)).append(' ');
        }
    }

    private static void names(StringBuilder out, List<String> names) {
        out.append('(');
        for (int i = 0; i < names.size(); i++) {
            out.append(i == 0 ? "" : ", ").append(quote(names.get(i)));
        }
        out.append(')');
    }

    private static void reference(StringBuilder out, Statement.Reference reference) {
        out.append(quote(reference.table().name()));
        if (!reference.columns().isEmpty()) {
            out.append(' ');
            names(out, reference.columns());
        }
        out.append(" ON DELETE ").append(reference.onDelete().sql());
        out.append(" ON UPDATE ").append(reference.onUpdate().sql());
    }

    private static void print(StringBuilder out, Expr expr) {
        BiConsumer<StringBuilder, Expr> printer = PRINTERS.get(expr.getClass());
        if (printer == null) {
            throw new MimirException(
                    SqlState.FEATURE_NOT_SUPPORTED, "subqueries and parameters are not allowed in a definition");
        }
        printer.accept(out, expr);
    }

    private static void literal(StringBuilder out, @Nullable Object value) {
        if (value == null) {
            out.append("NULL");
        } else if (value instanceof String text) {
            out.append('\'').append(text.replace("'", "''")).append('\'');
        } else if (value instanceof Boolean flag) {
            out.append(flag ? "TRUE" : "FALSE");
        } else {
            String number = value.toString();
            out.append(number.startsWith("-") ? "(" + number + ")" : number);
        }
    }

    private static void columnRef(StringBuilder out, Expr.Column column) {
        if (column.qualifier() != null) {
            out.append(quote(column.qualifier())).append('.');
        }
        out.append(quote(column.name()));
    }

    private static void unary(StringBuilder out, String operator, Expr operand) {
        out.append('(').append(operator).append('(');
        print(out, operand);
        out.append("))");
    }

    private static void binary(StringBuilder out, Expr.Binary binary) {
        out.append('(');
        print(out, binary.left());
        out.append(' ').append(binary.op().symbol()).append(' ');
        print(out, binary.right());
        out.append(')');
    }

    private static void isNull(StringBuilder out, Expr.IsNull test) {
        out.append('(');
        print(out, test.operand());
        out.append(test.negated() ? " IS NOT NULL)" : " IS NULL)");
    }

    private static void between(StringBuilder out, Expr.Between between) {
        out.append('(');
        print(out, between.operand());
        out.append(between.negated() ? " NOT BETWEEN " : " BETWEEN ");
        print(out, between.low());
        out.append(" AND ");
        print(out, between.high());
        out.append(')');
    }

    private static void inList(StringBuilder out, Expr.InList in) {
        out.append('(');
        print(out, in.operand());
        out.append(in.negated() ? " NOT IN " : " IN ");
        list(out, in.items());
        out.append(')');
    }

    private static void like(StringBuilder out, Expr.Like like) {
        out.append('(');
        print(out, like.operand());
        out.append(like.negated() ? " NOT" : "").append(like.caseInsensitive() ? " ILIKE " : " LIKE ");
        print(out, like.pattern());
        out.append(')');
    }

    private static void caseOf(StringBuilder out, Expr.Case choice) {
        out.append("CASE");
        if (choice.operand() != null) {
            out.append(' ');
            print(out, choice.operand());
        }
        for (Expr.When when : choice.whens()) {
            out.append(" WHEN ");
            print(out, when.condition());
            out.append(" THEN ");
            print(out, when.result());
        }
        if (choice.otherwise() != null) {
            out.append(" ELSE ");
            print(out, choice.otherwise());
        }
        out.append(" END");
    }

    private static void cast(StringBuilder out, Expr.Cast cast) {
        out.append("CAST(");
        print(out, cast.operand());
        out.append(" AS ").append(type(cast.type())).append(')');
    }

    private static void call(StringBuilder out, Expr.Call call) {
        out.append(call.name());
        if (call.star()) {
            out.append("(*)");
        } else {
            list(out, call.distinct() ? "(DISTINCT " : "(", call.args());
        }
    }

    private static void list(StringBuilder out, List<Expr> items) {
        list(out, "(", items);
    }

    private static void list(StringBuilder out, String open, List<Expr> items) {
        out.append(open);
        for (int i = 0; i < items.size(); i++) {
            out.append(i == 0 ? "" : ", ");
            print(out, items.get(i));
        }
        out.append(')');
    }
}
