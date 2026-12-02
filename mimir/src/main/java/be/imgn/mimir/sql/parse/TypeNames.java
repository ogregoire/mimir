package be.imgn.mimir.sql.parse;

import be.imgn.mimir.type.TypeKind;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The spellings of SQL type names. */
final class TypeNames {

    private static final Map<String, TypeKind> KINDS = Map.ofEntries(
            Map.entry("boolean", TypeKind.BOOLEAN),
            Map.entry("bool", TypeKind.BOOLEAN),
            Map.entry("smallint", TypeKind.SMALLINT),
            Map.entry("int2", TypeKind.SMALLINT),
            Map.entry("integer", TypeKind.INTEGER),
            Map.entry("int", TypeKind.INTEGER),
            Map.entry("int4", TypeKind.INTEGER),
            Map.entry("serial", TypeKind.INTEGER),
            Map.entry("bigint", TypeKind.BIGINT),
            Map.entry("int8", TypeKind.BIGINT),
            Map.entry("bigserial", TypeKind.BIGINT),
            Map.entry("real", TypeKind.REAL),
            Map.entry("float4", TypeKind.REAL),
            Map.entry("double", TypeKind.DOUBLE),
            Map.entry("float8", TypeKind.DOUBLE),
            Map.entry("float", TypeKind.DOUBLE),
            Map.entry("numeric", TypeKind.NUMERIC),
            Map.entry("decimal", TypeKind.NUMERIC),
            Map.entry("text", TypeKind.TEXT),
            Map.entry("varchar", TypeKind.TEXT),
            Map.entry("character", TypeKind.TEXT),
            Map.entry("char", TypeKind.TEXT),
            Map.entry("bytea", TypeKind.BYTEA),
            Map.entry("date", TypeKind.DATE),
            Map.entry("time", TypeKind.TIME),
            Map.entry("timestamp", TypeKind.TIMESTAMP),
            Map.entry("timestamptz", TypeKind.TIMESTAMPTZ),
            Map.entry("uuid", TypeKind.UUID));

    private TypeNames() {}

    static @Nullable TypeKind find(String name) {
        return KINDS.get(name);
    }

    static boolean isSerial(String name) {
        return "serial".equals(name) || "bigserial".equals(name);
    }
}
