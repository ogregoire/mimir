package be.imgn.mimir.sql.ast;

import be.imgn.mimir.DataType;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A SQL statement. */
public sealed interface Statement
        permits Query,
                Statement.Insert,
                Statement.Update,
                Statement.Delete,
                Statement.Truncate,
                Statement.CreateTable,
                Statement.DropTable,
                Statement.CreateIndex,
                Statement.DropIndex,
                Statement.Begin,
                Statement.Commit,
                Statement.Rollback,
                Statement.Savepoint,
                Statement.Release,
                Statement.SetTransaction,
                Statement.Vacuum,
                Statement.Explain {

    /**
     * {@code INSERT INTO table [(columns)] query [ON CONFLICT ...] [RETURNING ...]}.
     *
     * @param table the table name
     * @param columns the column names, possibly empty
     * @param source the query producing the rows
     * @param onConflict the ON CONFLICT clause, or null
     * @param returning the RETURNING list, possibly empty
     * @param position the one-based position in the SQL text, for error messages
     */
    record Insert(
            QualifiedName table,
            List<String> columns,
            Query source,
            @Nullable OnConflict onConflict,
            List<Query.SelectItem> returning,
            int position)
            implements Statement {}

    /**
     * {@code ON CONFLICT [(columns)] DO NOTHING} or {@code DO UPDATE SET ...}.
     *
     * @param columns the column names, possibly empty
     * @param updates the assignments of DO UPDATE, empty for DO NOTHING
     * @param where the WHERE condition, or null
     */
    record OnConflict(
            List<String> columns,
            List<Assignment> updates,
            @Nullable Expr where) {}

    /**
     * {@code column = value} in {@code UPDATE ... SET}.
     *
     * @param column the column name
     * @param value the constant value, or null for SQL NULL
     */
    record Assignment(String column, Expr value) {}

    /**
     * {@code UPDATE table SET ... [WHERE ...] [RETURNING ...]}.
     *
     * @param table the table name
     * @param alias the alias, or null
     * @param assignments the SET assignments
     * @param where the WHERE condition, or null
     * @param returning the RETURNING list, possibly empty
     * @param position the one-based position in the SQL text, for error messages
     */
    record Update(
            QualifiedName table,
            @Nullable String alias,
            List<Assignment> assignments,
            @Nullable Expr where,
            List<Query.SelectItem> returning,
            int position)
            implements Statement {}

    /**
     * {@code DELETE FROM table [WHERE ...] [RETURNING ...]}.
     *
     * @param table the table name
     * @param alias the alias, or null
     * @param where the WHERE condition, or null
     * @param returning the RETURNING list, possibly empty
     * @param position the one-based position in the SQL text, for error messages
     */
    record Delete(
            QualifiedName table,
            @Nullable String alias,
            @Nullable Expr where,
            List<Query.SelectItem> returning,
            int position)
            implements Statement {}

    /**
     * {@code TRUNCATE [TABLE] table}.
     *
     * @param table the table name
     * @param position the one-based position in the SQL text, for error messages
     */
    record Truncate(QualifiedName table, int position) implements Statement {}

    /**
     * {@code CREATE TABLE [IF NOT EXISTS] name (columns and constraints)}.
     *
     * @param name the name
     * @param ifNotExists whether IF NOT EXISTS was given
     * @param columns the column names, possibly empty
     * @param constraints the table constraints
     * @param position the one-based position in the SQL text, for error messages
     */
    record CreateTable(
            QualifiedName name,
            boolean ifNotExists,
            List<ColumnDef> columns,
            List<TableConstraint> constraints,
            int position)
            implements Statement {}

    /**
     * A column definition with its column constraints.
     *
     * @param name the name
     * @param type the data type
     * @param notNull whether NOT NULL was given
     * @param primaryKey whether PRIMARY KEY was given
     * @param unique whether the values must be unique
     * @param identity whether the column is an identity column
     * @param defaultValue the DEFAULT expression, or null
     * @param defaultText the DEFAULT expression as written, or null
     * @param check the CHECK condition, or null
     * @param references the referenced table and columns
     */
    record ColumnDef(
            String name,
            DataType type,
            boolean notNull,
            boolean primaryKey,
            boolean unique,
            boolean identity,
            @Nullable Expr defaultValue,
            @Nullable String defaultText,
            @Nullable Expr check,
            @Nullable Reference references) {}

    /**
     * The target of a foreign key.
     *
     * @param table the table name
     * @param columns the column names, possibly empty
     * @param onDelete what happens to the referencing rows when the referenced row is deleted
     * @param onUpdate what happens to the referencing rows when the referenced key changes
     */
    record Reference(
            QualifiedName table, List<String> columns, ReferentialAction onDelete, ReferentialAction onUpdate) {}

    /** A table constraint. */
    sealed interface TableConstraint {}

    /**
     * {@code PRIMARY KEY (columns)}.
     *
     * @param name the name
     * @param columns the column names, possibly empty
     */
    record PrimaryKey(@Nullable String name, List<String> columns) implements TableConstraint {}

    /**
     * {@code UNIQUE (columns)}.
     *
     * @param name the name
     * @param columns the column names, possibly empty
     */
    record Unique(@Nullable String name, List<String> columns) implements TableConstraint {}

    /**
     * {@code CHECK (expression)}.
     *
     * @param name the name
     * @param condition the condition
     */
    record Check(@Nullable String name, Expr condition) implements TableConstraint {}

    /**
     * {@code FOREIGN KEY (columns) REFERENCES table (columns)}.
     *
     * @param name the name
     * @param columns the column names, possibly empty
     * @param references the referenced table and columns
     */
    record ForeignKey(@Nullable String name, List<String> columns, Reference references) implements TableConstraint {}

    /**
     * {@code DROP TABLE [IF EXISTS] names}.
     *
     * @param names the object names
     * @param ifExists whether IF EXISTS was given
     * @param position the one-based position in the SQL text, for error messages
     */
    record DropTable(List<QualifiedName> names, boolean ifExists, int position) implements Statement {}

    /**
     * {@code CREATE [UNIQUE] INDEX [IF NOT EXISTS] name ON table (columns)}.
     *
     * @param name the name
     * @param table the table name
     * @param columns the column names, possibly empty
     * @param unique whether the values must be unique
     * @param ifNotExists whether IF NOT EXISTS was given
     * @param position the one-based position in the SQL text, for error messages
     */
    record CreateIndex(
            @Nullable String name,
            QualifiedName table,
            List<IndexColumn> columns,
            boolean unique,
            boolean ifNotExists,
            int position)
            implements Statement {}

    /**
     * A column of an index with its direction.
     *
     * @param name the name
     * @param descending whether the order is descending
     */
    record IndexColumn(String name, boolean descending) {}

    /**
     * {@code DROP INDEX [IF EXISTS] name}.
     *
     * @param name the name
     * @param ifExists whether IF EXISTS was given
     * @param position the one-based position in the SQL text, for error messages
     */
    record DropIndex(QualifiedName name, boolean ifExists, int position) implements Statement {}

    /**
     * {@code BEGIN} or {@code START TRANSACTION}, optionally with an isolation level.
     *
     * @param isolation the isolation level, or null
     */
    record Begin(@Nullable Isolation isolation) implements Statement {}

    /** {@code COMMIT}. */
    record Commit() implements Statement {}

    /**
     * {@code ROLLBACK [TO SAVEPOINT name]}.
     *
     * @param savepoint the savepoint to roll back to, or null
     */
    record Rollback(@Nullable String savepoint) implements Statement {}

    /**
     * {@code SAVEPOINT name}.
     *
     * @param name the name
     */
    record Savepoint(String name) implements Statement {}

    /**
     * {@code RELEASE [SAVEPOINT] name}.
     *
     * @param name the name
     */
    record Release(String name) implements Statement {}

    /**
     * {@code SET TRANSACTION ISOLATION LEVEL level}.
     *
     * @param isolation the isolation level
     */
    record SetTransaction(Isolation isolation) implements Statement {}

    /**
     * {@code VACUUM [table]}.
     *
     * @param table the table to vacuum, or null for every table
     */
    record Vacuum(@Nullable QualifiedName table) implements Statement {}

    /**
     * {@code EXPLAIN statement}.
     *
     * @param statement the statement
     */
    record Explain(Statement statement) implements Statement {}

    /** Transaction isolation levels. */
    enum Isolation {
        /** {@code READ COMMITTED}; also used for {@code READ UNCOMMITTED}. */
        READ_COMMITTED,
        /** {@code REPEATABLE READ}: snapshot isolation. */
        REPEATABLE_READ,
        /** {@code SERIALIZABLE}. */
        SERIALIZABLE
    }
}
