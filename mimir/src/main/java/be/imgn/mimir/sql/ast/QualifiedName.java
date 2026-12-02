package be.imgn.mimir.sql.ast;

import org.jspecify.annotations.Nullable;

/**
 * The name of a schema object, optionally qualified by its schema.
 *
 * @param schema the schema, or null for the default one
 * @param name the object name
 */
public record QualifiedName(@Nullable String schema, String name) {

    @Override
    public String toString() {
        return schema == null ? name : schema + "." + name;
    }
}
