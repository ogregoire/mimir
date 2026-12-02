package be.imgn.mimir.jdbc;

import be.imgn.mimir.TypeKind;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * What the database is and contains.
 *
 * <p>The listings are queries over the catalog tables the engine exposes ({@code information_schema.tables},
 * {@code information_schema.columns}, {@code mimir_catalog.index_columns}), with the column names JDBC prescribes.
 * There is one catalog, {@value #CATALOG}, and one schema, {@value #SCHEMA}. What the database does not have — foreign
 * keys, procedures, privileges, user-defined types — is listed as empty.
 */
final class MimirDatabaseMetaData extends MetaDataDefaults {

    static final String CATALOG = "mimir";
    static final String SCHEMA = "public";

    private static final String VERSION = "0.1.0";
    private static final int JDBC_MAJOR = 4;
    private static final int JDBC_MINOR = 3;
    private static final String ANY = "%";
    private static final String NO_TEXT = "CAST(NULL AS TEXT)";
    private static final String NO_NUMBER = "CAST(NULL AS INTEGER)";
    private static final String TABLE_COLUMNS =
            "table_catalog AS \"TABLE_CAT\", table_schema AS \"TABLE_SCHEM\"," + " table_name AS \"TABLE_NAME\"";
    private static final String KEY_TABLE =
            "'" + CATALOG + "' AS \"TABLE_CAT\", '" + SCHEMA + "' AS \"TABLE_SCHEM\", table_name AS \"TABLE_NAME\"";
    private static final Map<String, TypeInfo> TYPES = new LinkedHashMap<>();

    private final MimirConnection connection;

    static {
        for (TypeKind kind : TypeKind.values()) {
            if (kind != TypeKind.UNKNOWN) {
                TYPES.put(TypeInfo.of(kind).name(), TypeInfo.of(kind));
            }
        }
        TYPES.put("varchar", TypeInfo.of(TypeKind.TEXT));
    }

    MimirDatabaseMetaData(MimirConnection connection) {
        this.connection = connection;
    }

    // ---------------------------------------------------------------- queries

    /** Runs a catalog query whose statement is closed with its result set. */
    private ResultSet query(String sql, @Nullable Object... parameters) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        for (int i = 0; i < parameters.length; i++) {
            statement.setObject(i + 1, parameters[i]);
        }
        statement.closeOnCompletion();
        return statement.executeQuery();
    }

    /** A result set without rows whose columns have the given names. */
    private ResultSet empty(String... columns) throws SQLException {
        StringJoiner select = new StringJoiner(", ", "SELECT ", " WHERE false");
        for (String column : columns) {
            select.add(NO_TEXT + " AS \"" + column + "\"");
        }
        return query(select.toString());
    }

    private static String pattern(@Nullable String given) {
        return given == null ? ANY : given;
    }

    /** 1 if a catalog and schema a caller named can only mean this database's, else 0. */
    private static int here(@Nullable String catalog, @Nullable String schema) {
        boolean catalogMatches = catalog == null || catalog.isEmpty() || CATALOG.equals(catalog);
        boolean schemaMatches = schema == null || schema.isEmpty() || SCHEMA.equals(schema);
        return catalogMatches && schemaMatches ? 1 : 0;
    }

    /** A SQL expression giving, for the name of a type in a column, one property of that type. */
    private static String byTypeName(String column, String otherwise, Function<TypeInfo, Object> of) {
        StringBuilder expression = new StringBuilder("CASE ").append(column);
        TYPES.forEach((name, info) ->
                expression.append(" WHEN '").append(name).append("' THEN ").append(of.apply(info)));
        return expression.append(" ELSE ").append(otherwise).append(" END").toString();
    }

    // ---------------------------------------------------------------- listings

    @Override
    public ResultSet getTables(
            @Nullable String catalog,
            @Nullable String schemaPattern,
            @Nullable String tableNamePattern,
            String @Nullable [] types)
            throws SQLException {
        boolean wanted = types == null || Arrays.asList(types).contains("TABLE");
        return query(
                "SELECT " + TABLE_COLUMNS + ", 'TABLE' AS \"TABLE_TYPE\", " + NO_TEXT + " AS \"REMARKS\", " + NO_TEXT
                        + " AS \"TYPE_CAT\", " + NO_TEXT + " AS \"TYPE_SCHEM\", " + NO_TEXT + " AS \"TYPE_NAME\", "
                        + NO_TEXT + " AS \"SELF_REFERENCING_COL_NAME\", " + NO_TEXT + " AS \"REF_GENERATION\""
                        + " FROM information_schema.tables"
                        + " WHERE table_schema LIKE ? AND table_name LIKE ? AND 1 = ? ORDER BY table_name",
                pattern(schemaPattern),
                pattern(tableNamePattern),
                wanted ? here(catalog, null) : 0);
    }

    @Override
    public ResultSet getColumns(
            @Nullable String catalog,
            @Nullable String schemaPattern,
            @Nullable String tableNamePattern,
            @Nullable String columnNamePattern)
            throws SQLException {
        String size = "coalesce(character_maximum_length, numeric_precision, "
                + byTypeName("data_type", "0", TypeInfo::precision) + ")";
        return query(
                "SELECT " + TABLE_COLUMNS + ", column_name AS \"COLUMN_NAME\", "
                        + byTypeName("data_type", Integer.toString(Types.OTHER), TypeInfo::jdbcType)
                        + " AS \"DATA_TYPE\", data_type AS \"TYPE_NAME\", " + size + " AS \"COLUMN_SIZE\", " + NO_NUMBER
                        + " AS \"BUFFER_LENGTH\", coalesce(numeric_scale, 0) AS \"DECIMAL_DIGITS\","
                        + " 10 AS \"NUM_PREC_RADIX\","
                        + " CASE is_nullable WHEN 'YES' THEN 1 ELSE 0 END AS \"NULLABLE\", " + NO_TEXT
                        + " AS \"REMARKS\", column_default AS \"COLUMN_DEF\", " + NO_NUMBER + " AS \"SQL_DATA_TYPE\", "
                        + NO_NUMBER + " AS \"SQL_DATETIME_SUB\", " + size + " AS \"CHAR_OCTET_LENGTH\","
                        + " ordinal_position AS \"ORDINAL_POSITION\", is_nullable AS \"IS_NULLABLE\", " + NO_TEXT
                        + " AS \"SCOPE_CATALOG\", " + NO_TEXT + " AS \"SCOPE_SCHEMA\", " + NO_TEXT
                        + " AS \"SCOPE_TABLE\", " + NO_NUMBER + " AS \"SOURCE_DATA_TYPE\","
                        + " is_identity AS \"IS_AUTOINCREMENT\", 'NO' AS \"IS_GENERATEDCOLUMN\""
                        + " FROM information_schema.columns"
                        + " WHERE table_schema LIKE ? AND table_name LIKE ? AND column_name LIKE ? AND 1 = ?"
                        + " ORDER BY table_name, ordinal_position",
                pattern(schemaPattern),
                pattern(tableNamePattern),
                pattern(columnNamePattern),
                here(catalog, null));
    }

    @Override
    public ResultSet getPrimaryKeys(@Nullable String catalog, @Nullable String schema, String table)
            throws SQLException {
        return query(
                "SELECT " + KEY_TABLE + ", column_name AS \"COLUMN_NAME\", ordinal_position AS \"KEY_SEQ\","
                        + " index_name AS \"PK_NAME\" FROM mimir_catalog.index_columns"
                        + " WHERE is_primary AND table_name = ? AND 1 = ? ORDER BY column_name",
                table,
                here(catalog, schema));
    }

    @Override
    public ResultSet getIndexInfo(
            @Nullable String catalog, @Nullable String schema, String table, boolean unique, boolean approximate)
            throws SQLException {
        return query(
                "SELECT " + KEY_TABLE + ", NOT is_unique AS \"NON_UNIQUE\", " + NO_TEXT + " AS \"INDEX_QUALIFIER\","
                        + " index_name AS \"INDEX_NAME\", " + DatabaseMetaData.tableIndexOther + " AS \"TYPE\","
                        + " ordinal_position AS \"ORDINAL_POSITION\", column_name AS \"COLUMN_NAME\","
                        + " CASE WHEN is_descending THEN 'D' ELSE 'A' END AS \"ASC_OR_DESC\","
                        + " 0 AS \"CARDINALITY\", 0 AS \"PAGES\", " + NO_TEXT + " AS \"FILTER_CONDITION\""
                        + " FROM mimir_catalog.index_columns"
                        + " WHERE table_name = ? AND (is_unique OR 0 = ?) AND 1 = ?"
                        + " ORDER BY is_unique DESC, index_name, ordinal_position",
                table,
                unique ? 1 : 0,
                here(catalog, schema));
    }

    @Override
    public ResultSet getSchemas() throws SQLException {
        return getSchemas(null, null);
    }

    @Override
    public ResultSet getSchemas(@Nullable String catalog, @Nullable String schemaPattern) throws SQLException {
        return query(
                "SELECT '" + SCHEMA + "' AS \"TABLE_SCHEM\", '" + CATALOG + "' AS \"TABLE_CATALOG\"" + " WHERE '"
                        + SCHEMA + "' LIKE ? AND 1 = ?",
                pattern(schemaPattern),
                here(catalog, null));
    }

    @Override
    public ResultSet getCatalogs() throws SQLException {
        return query("SELECT '" + CATALOG + "' AS \"TABLE_CAT\"");
    }

    @Override
    public ResultSet getTableTypes() throws SQLException {
        return query("SELECT 'TABLE' AS \"TABLE_TYPE\"");
    }

    @Override
    public ResultSet getTypeInfo() throws SQLException {
        StringJoiner rows = new StringJoiner(", ");
        TYPES.forEach((name, info) -> rows.add("('" + name + "', " + info.jdbcType() + ", " + info.precision() + ", "
                + (info.signed() ? "false" : "true") + ")"));
        return query("SELECT column1 AS \"TYPE_NAME\", column2 AS \"DATA_TYPE\", column3 AS \"PRECISION\", " + NO_TEXT
                + " AS \"LITERAL_PREFIX\", " + NO_TEXT + " AS \"LITERAL_SUFFIX\", " + NO_TEXT
                + " AS \"CREATE_PARAMS\", "
                + DatabaseMetaData.typeNullable
                + " AS \"NULLABLE\", column1 IN ('text', 'varchar') AS \"CASE_SENSITIVE\", "
                + DatabaseMetaData.typeSearchable + " AS \"SEARCHABLE\", column4 AS \"UNSIGNED_ATTRIBUTE\","
                + " false AS \"FIXED_PREC_SCALE\", false AS \"AUTO_INCREMENT\", column1 AS \"LOCAL_TYPE_NAME\","
                + " 0 AS \"MINIMUM_SCALE\", 0 AS \"MAXIMUM_SCALE\", " + NO_NUMBER + " AS \"SQL_DATA_TYPE\", "
                + NO_NUMBER
                + " AS \"SQL_DATETIME_SUB\", 10 AS \"NUM_PREC_RADIX\" FROM (VALUES " + rows + ") types"
                + " ORDER BY column2, column1");
    }

    @Override
    public ResultSet getImportedKeys(@Nullable String catalog, @Nullable String schema, String table)
            throws SQLException {
        return keys("table_name = ? AND 1 = ?", "referenced_table_name", table, here(catalog, schema));
    }

    @Override
    public ResultSet getExportedKeys(@Nullable String catalog, @Nullable String schema, String table)
            throws SQLException {
        return keys("referenced_table_name = ? AND 1 = ?", "table_name", table, here(catalog, schema));
    }

    @Override
    public ResultSet getCrossReference(
            @Nullable String parentCatalog,
            @Nullable String parentSchema,
            String parentTable,
            @Nullable String foreignCatalog,
            @Nullable String foreignSchema,
            String foreignTable)
            throws SQLException {
        return keys(
                "referenced_table_name = ? AND table_name = ? AND 1 = ?",
                "table_name",
                parentTable,
                foreignTable,
                Math.min(here(parentCatalog, parentSchema), here(foreignCatalog, foreignSchema)));
    }

    /** The foreign keys a condition selects, as JDBC describes them, ordered by a table name and then in key order. */
    private ResultSet keys(String condition, String order, @Nullable Object... parameters) throws SQLException {
        String place = "'" + CATALOG + "' AS \"%1$sTABLE_CAT\", '" + SCHEMA + "' AS \"%1$sTABLE_SCHEM\", ";
        return query(
                "SELECT " + String.format(Locale.ROOT, place, "PK")
                        + "referenced_table_name AS \"PKTABLE_NAME\", referenced_column_name AS \"PKCOLUMN_NAME\", "
                        + String.format(Locale.ROOT, place, "FK")
                        + "table_name AS \"FKTABLE_NAME\", column_name AS \"FKCOLUMN_NAME\","
                        + " ordinal_position AS \"KEY_SEQ\", " + rule("update_rule") + " AS \"UPDATE_RULE\", "
                        + rule("delete_rule") + " AS \"DELETE_RULE\", constraint_name AS \"FK_NAME\","
                        + " referenced_index_name AS \"PK_NAME\", " + DatabaseMetaData.importedKeyNotDeferrable
                        + " AS \"DEFERRABILITY\" FROM mimir_catalog.foreign_keys WHERE " + condition
                        + " ORDER BY " + order + ", constraint_name, ordinal_position",
                parameters);
    }

    /** A SQL expression giving the JDBC code of the referential action named in a column. */
    private static String rule(String column) {
        return "CASE WHEN " + column + " = 'CASCADE' THEN " + DatabaseMetaData.importedKeyCascade
                + " WHEN " + column + " = 'RESTRICT' THEN " + DatabaseMetaData.importedKeyRestrict
                + " WHEN " + column + " = 'SET NULL' THEN " + DatabaseMetaData.importedKeySetNull
                + " WHEN " + column + " = 'SET DEFAULT' THEN " + DatabaseMetaData.importedKeySetDefault
                + " ELSE " + DatabaseMetaData.importedKeyNoAction + " END";
    }

    @Override
    public ResultSet getProcedures(
            @Nullable String catalog, @Nullable String schemaPattern, @Nullable String procedureNamePattern)
            throws SQLException {
        return empty(
                "PROCEDURE_CAT",
                "PROCEDURE_SCHEM",
                "PROCEDURE_NAME",
                "RESERVED1",
                "RESERVED2",
                "RESERVED3",
                "REMARKS",
                "PROCEDURE_TYPE",
                "SPECIFIC_NAME");
    }

    @Override
    public ResultSet getFunctions(
            @Nullable String catalog, @Nullable String schemaPattern, @Nullable String functionNamePattern)
            throws SQLException {
        return empty("FUNCTION_CAT", "FUNCTION_SCHEM", "FUNCTION_NAME", "REMARKS", "FUNCTION_TYPE", "SPECIFIC_NAME");
    }

    @Override
    public ResultSet getUDTs(
            @Nullable String catalog,
            @Nullable String schemaPattern,
            @Nullable String typeNamePattern,
            int @Nullable [] types)
            throws SQLException {
        return empty("TYPE_CAT", "TYPE_SCHEM", "TYPE_NAME", "CLASS_NAME", "DATA_TYPE", "REMARKS", "BASE_TYPE");
    }

    @Override
    public ResultSet getTablePrivileges(
            @Nullable String catalog, @Nullable String schemaPattern, @Nullable String tableNamePattern)
            throws SQLException {
        return empty("TABLE_CAT", "TABLE_SCHEM", "TABLE_NAME", "GRANTOR", "GRANTEE", "PRIVILEGE", "IS_GRANTABLE");
    }

    @Override
    public ResultSet getBestRowIdentifier(
            @Nullable String catalog, @Nullable String schema, String table, int scope, boolean nullable)
            throws SQLException {
        return rowColumns();
    }

    @Override
    public ResultSet getVersionColumns(@Nullable String catalog, @Nullable String schema, String table)
            throws SQLException {
        return rowColumns();
    }

    private ResultSet rowColumns() throws SQLException {
        return empty(
                "SCOPE",
                "COLUMN_NAME",
                "DATA_TYPE",
                "TYPE_NAME",
                "COLUMN_SIZE",
                "BUFFER_LENGTH",
                "DECIMAL_DIGITS",
                "PSEUDO_COLUMN");
    }

    @Override
    public ResultSet getClientInfoProperties() throws SQLException {
        return empty("NAME", "MAX_LEN", "DEFAULT_VALUE", "DESCRIPTION");
    }

    // ---------------------------------------------------------------- identity and capabilities

    @Override
    public Connection getConnection() {
        return connection;
    }

    @Override
    public String getURL() {
        return connection.url();
    }

    @Override
    public String getDatabaseProductVersion() {
        return VERSION;
    }

    @Override
    public String getDriverVersion() {
        return VERSION;
    }

    @Override
    public int getDatabaseMajorVersion() {
        return 0;
    }

    @Override
    public int getDatabaseMinorVersion() {
        return 1;
    }

    @Override
    public int getDriverMajorVersion() {
        return 0;
    }

    @Override
    public int getDriverMinorVersion() {
        return 1;
    }

    @Override
    public int getJDBCMajorVersion() {
        return JDBC_MAJOR;
    }

    @Override
    public int getJDBCMinorVersion() {
        return JDBC_MINOR;
    }

    @Override
    public int getDefaultTransactionIsolation() {
        return Connection.TRANSACTION_READ_COMMITTED;
    }

    @Override
    public boolean supportsTransactionIsolationLevel(int level) {
        return level == Connection.TRANSACTION_READ_UNCOMMITTED
                || level == Connection.TRANSACTION_READ_COMMITTED
                || level == Connection.TRANSACTION_REPEATABLE_READ;
    }

    @Override
    public int getResultSetHoldability() {
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    @Override
    public boolean supportsResultSetHoldability(int holdability) {
        return holdability == ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    @Override
    public boolean supportsResultSetType(int type) {
        return type == ResultSet.TYPE_FORWARD_ONLY;
    }

    @Override
    public boolean supportsResultSetConcurrency(int type, int concurrency) {
        return type == ResultSet.TYPE_FORWARD_ONLY && concurrency == ResultSet.CONCUR_READ_ONLY;
    }

    @Override
    public int getSQLStateType() {
        return DatabaseMetaData.sqlStateSQL;
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
        if (type.isInstance(this)) {
            return type.cast(this);
        }
        throw new SQLException("not a wrapper for " + type.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> type) {
        return type.isInstance(this);
    }
}
