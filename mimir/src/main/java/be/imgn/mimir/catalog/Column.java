package be.imgn.mimir.catalog;

import be.imgn.mimir.DataType;
import be.imgn.mimir.sql.ast.Expr;
import org.jspecify.annotations.Nullable;

/**
 * A column of a table.
 *
 * @param name the column name
 * @param type the data type
 * @param notNull whether nulls are rejected
 * @param identity whether a missing value is taken from the table's identity counter
 * @param defaultValue the expression giving a missing value, or null
 * @param defaultText the default expression as it was written, or null
 */
public record Column(
        String name,
        DataType type,
        boolean notNull,
        boolean identity,
        @Nullable Expr defaultValue,
        @Nullable String defaultText) {}
