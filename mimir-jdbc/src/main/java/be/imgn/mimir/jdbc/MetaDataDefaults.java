package be.imgn.mimir.jdbc;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.RowIdLifetime;
import java.sql.SQLException;
import org.jspecify.annotations.Nullable;

/**
 * The fixed answers of the database metadata: what the SQL dialect supports and how names are treated. Limits are
 * reported as unknown and listings are refused here; {@link MimirDatabaseMetaData} adds what depends on the database.
 */
abstract class MetaDataDefaults implements DatabaseMetaData {

    @Override
    public boolean allProceduresAreCallable() throws SQLException {
        return false;
    }

    @Override
    public boolean allTablesAreSelectable() throws SQLException {
        return true;
    }

    @Override
    public String getURL() throws SQLException {
        return "";
    }

    @Override
    public String getUserName() throws SQLException {
        return "";
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        return false;
    }

    @Override
    public boolean nullsAreSortedHigh() throws SQLException {
        return true;
    }

    @Override
    public boolean nullsAreSortedLow() throws SQLException {
        return false;
    }

    @Override
    public boolean nullsAreSortedAtStart() throws SQLException {
        return false;
    }

    @Override
    public boolean nullsAreSortedAtEnd() throws SQLException {
        return false;
    }

    @Override
    public String getDatabaseProductName() throws SQLException {
        return "Mimir";
    }

    @Override
    public String getDatabaseProductVersion() throws SQLException {
        return "";
    }

    @Override
    public String getDriverName() throws SQLException {
        return "Mimir JDBC";
    }

    @Override
    public String getDriverVersion() throws SQLException {
        return "";
    }

    @Override
    public int getDriverMajorVersion() {
        return 0;
    }

    @Override
    public int getDriverMinorVersion() {
        return 0;
    }

    @Override
    public boolean usesLocalFiles() throws SQLException {
        return false;
    }

    @Override
    public boolean usesLocalFilePerTable() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsMixedCaseIdentifiers() throws SQLException {
        return false;
    }

    @Override
    public boolean storesUpperCaseIdentifiers() throws SQLException {
        return false;
    }

    @Override
    public boolean storesLowerCaseIdentifiers() throws SQLException {
        return true;
    }

    @Override
    public boolean storesMixedCaseIdentifiers() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsMixedCaseQuotedIdentifiers() throws SQLException {
        return true;
    }

    @Override
    public boolean storesUpperCaseQuotedIdentifiers() throws SQLException {
        return false;
    }

    @Override
    public boolean storesLowerCaseQuotedIdentifiers() throws SQLException {
        return false;
    }

    @Override
    public boolean storesMixedCaseQuotedIdentifiers() throws SQLException {
        return true;
    }

    @Override
    public String getIdentifierQuoteString() throws SQLException {
        return "\"";
    }

    @Override
    public String getSQLKeywords() throws SQLException {
        return "";
    }

    @Override
    public String getNumericFunctions() throws SQLException {
        return "abs,ceil,ceiling,floor,round,sqrt";
    }

    @Override
    public String getStringFunctions() throws SQLException {
        return "char_length,length,lower,ltrim,replace,rtrim,substr,substring,trim,upper";
    }

    @Override
    public String getSystemFunctions() throws SQLException {
        return "coalesce,nullif";
    }

    @Override
    public String getTimeDateFunctions() throws SQLException {
        return "now";
    }

    @Override
    public String getSearchStringEscape() throws SQLException {
        return "\\";
    }

    @Override
    public String getExtraNameCharacters() throws SQLException {
        return "";
    }

    @Override
    public boolean supportsAlterTableWithAddColumn() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsAlterTableWithDropColumn() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsColumnAliasing() throws SQLException {
        return true;
    }

    @Override
    public boolean nullPlusNonNullIsNull() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsConvert() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsConvert(int p0, int p1) throws SQLException {
        return false;
    }

    @Override
    public boolean supportsTableCorrelationNames() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsDifferentTableCorrelationNames() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsExpressionsInOrderBy() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsOrderByUnrelated() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsGroupBy() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsGroupByUnrelated() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsGroupByBeyondSelect() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsLikeEscapeClause() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsMultipleResultSets() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsMultipleTransactions() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsNonNullableColumns() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsMinimumSQLGrammar() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsCoreSQLGrammar() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsExtendedSQLGrammar() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsANSI92EntryLevelSQL() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsANSI92IntermediateSQL() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsANSI92FullSQL() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsIntegrityEnhancementFacility() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsOuterJoins() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsFullOuterJoins() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsLimitedOuterJoins() throws SQLException {
        return true;
    }

    @Override
    public String getSchemaTerm() throws SQLException {
        return "schema";
    }

    @Override
    public String getProcedureTerm() throws SQLException {
        return "procedure";
    }

    @Override
    public String getCatalogTerm() throws SQLException {
        return "catalog";
    }

    @Override
    public boolean isCatalogAtStart() throws SQLException {
        return false;
    }

    @Override
    public String getCatalogSeparator() throws SQLException {
        return ".";
    }

    @Override
    public boolean supportsSchemasInDataManipulation() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsSchemasInProcedureCalls() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsSchemasInTableDefinitions() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsSchemasInIndexDefinitions() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsSchemasInPrivilegeDefinitions() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsCatalogsInDataManipulation() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsCatalogsInProcedureCalls() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsCatalogsInTableDefinitions() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsCatalogsInIndexDefinitions() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsCatalogsInPrivilegeDefinitions() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsPositionedDelete() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsPositionedUpdate() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsSelectForUpdate() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsStoredProcedures() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsSubqueriesInComparisons() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsSubqueriesInExists() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsSubqueriesInIns() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsSubqueriesInQuantifieds() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsCorrelatedSubqueries() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsUnion() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsUnionAll() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsOpenCursorsAcrossCommit() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsOpenCursorsAcrossRollback() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsOpenStatementsAcrossCommit() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsOpenStatementsAcrossRollback() throws SQLException {
        return true;
    }

    @Override
    public int getMaxBinaryLiteralLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxCharLiteralLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxColumnNameLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxColumnsInGroupBy() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxColumnsInIndex() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxColumnsInOrderBy() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxColumnsInSelect() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxColumnsInTable() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxConnections() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxCursorNameLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxIndexLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxSchemaNameLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxProcedureNameLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxCatalogNameLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxRowSize() throws SQLException {
        return 0;
    }

    @Override
    public boolean doesMaxRowSizeIncludeBlobs() throws SQLException {
        return false;
    }

    @Override
    public int getMaxStatementLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxStatements() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxTableNameLength() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxTablesInSelect() throws SQLException {
        return 0;
    }

    @Override
    public int getMaxUserNameLength() throws SQLException {
        return 0;
    }

    @Override
    public int getDefaultTransactionIsolation() throws SQLException {
        return 0;
    }

    @Override
    public boolean supportsTransactions() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsTransactionIsolationLevel(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean supportsDataDefinitionAndDataManipulationTransactions() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsDataManipulationTransactionsOnly() throws SQLException {
        return true;
    }

    @Override
    public boolean dataDefinitionCausesTransactionCommit() throws SQLException {
        return true;
    }

    @Override
    public boolean dataDefinitionIgnoredInTransactions() throws SQLException {
        return false;
    }

    @Override
    public @Nullable ResultSet getProcedures(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getProcedures");
    }

    @Override
    public @Nullable ResultSet getProcedureColumns(String p0, String p1, String p2, String p3) throws SQLException {
        throw Errors.unsupported("getProcedureColumns");
    }

    @Override
    public @Nullable ResultSet getTables(String p0, String p1, String p2, String[] p3) throws SQLException {
        throw Errors.unsupported("getTables");
    }

    @Override
    public @Nullable ResultSet getSchemas() throws SQLException {
        throw Errors.unsupported("getSchemas");
    }

    @Override
    public @Nullable ResultSet getSchemas(String p0, String p1) throws SQLException {
        throw Errors.unsupported("getSchemas");
    }

    @Override
    public @Nullable ResultSet getCatalogs() throws SQLException {
        throw Errors.unsupported("getCatalogs");
    }

    @Override
    public @Nullable ResultSet getTableTypes() throws SQLException {
        throw Errors.unsupported("getTableTypes");
    }

    @Override
    public @Nullable ResultSet getColumns(String p0, String p1, String p2, String p3) throws SQLException {
        throw Errors.unsupported("getColumns");
    }

    @Override
    public @Nullable ResultSet getColumnPrivileges(String p0, String p1, String p2, String p3) throws SQLException {
        throw Errors.unsupported("getColumnPrivileges");
    }

    @Override
    public @Nullable ResultSet getTablePrivileges(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getTablePrivileges");
    }

    @Override
    public @Nullable ResultSet getBestRowIdentifier(String p0, String p1, String p2, int p3, boolean p4)
            throws SQLException {
        throw Errors.unsupported("getBestRowIdentifier");
    }

    @Override
    public @Nullable ResultSet getVersionColumns(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getVersionColumns");
    }

    @Override
    public @Nullable ResultSet getPrimaryKeys(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getPrimaryKeys");
    }

    @Override
    public @Nullable ResultSet getImportedKeys(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getImportedKeys");
    }

    @Override
    public @Nullable ResultSet getExportedKeys(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getExportedKeys");
    }

    @Override
    public @Nullable ResultSet getCrossReference(String p0, String p1, String p2, String p3, String p4, String p5)
            throws SQLException {
        throw Errors.unsupported("getCrossReference");
    }

    @Override
    public @Nullable ResultSet getTypeInfo() throws SQLException {
        throw Errors.unsupported("getTypeInfo");
    }

    @Override
    public @Nullable ResultSet getIndexInfo(String p0, String p1, String p2, boolean p3, boolean p4)
            throws SQLException {
        throw Errors.unsupported("getIndexInfo");
    }

    @Override
    public boolean supportsResultSetType(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean supportsResultSetConcurrency(int p0, int p1) throws SQLException {
        return false;
    }

    @Override
    public boolean ownUpdatesAreVisible(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean ownDeletesAreVisible(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean ownInsertsAreVisible(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean othersUpdatesAreVisible(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean othersDeletesAreVisible(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean othersInsertsAreVisible(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean updatesAreDetected(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean deletesAreDetected(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean insertsAreDetected(int p0) throws SQLException {
        return false;
    }

    @Override
    public boolean supportsBatchUpdates() throws SQLException {
        return true;
    }

    @Override
    public @Nullable ResultSet getUDTs(String p0, String p1, String p2, int[] p3) throws SQLException {
        throw Errors.unsupported("getUDTs");
    }

    @Override
    public @Nullable Connection getConnection() throws SQLException {
        throw Errors.unsupported("getConnection");
    }

    @Override
    public boolean supportsSavepoints() throws SQLException {
        return true;
    }

    @Override
    public boolean supportsNamedParameters() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsMultipleOpenResults() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsGetGeneratedKeys() throws SQLException {
        return true;
    }

    @Override
    public @Nullable ResultSet getSuperTypes(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getSuperTypes");
    }

    @Override
    public @Nullable ResultSet getSuperTables(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getSuperTables");
    }

    @Override
    public @Nullable ResultSet getAttributes(String p0, String p1, String p2, String p3) throws SQLException {
        throw Errors.unsupported("getAttributes");
    }

    @Override
    public boolean supportsResultSetHoldability(int p0) throws SQLException {
        return false;
    }

    @Override
    public int getResultSetHoldability() throws SQLException {
        return 0;
    }

    @Override
    public int getDatabaseMajorVersion() throws SQLException {
        return 0;
    }

    @Override
    public int getDatabaseMinorVersion() throws SQLException {
        return 0;
    }

    @Override
    public int getJDBCMajorVersion() throws SQLException {
        return 0;
    }

    @Override
    public int getJDBCMinorVersion() throws SQLException {
        return 0;
    }

    @Override
    public int getSQLStateType() throws SQLException {
        return 0;
    }

    @Override
    public boolean locatorsUpdateCopy() throws SQLException {
        return false;
    }

    @Override
    public boolean supportsStatementPooling() throws SQLException {
        return false;
    }

    @Override
    public RowIdLifetime getRowIdLifetime() throws SQLException {
        return RowIdLifetime.ROWID_UNSUPPORTED;
    }

    @Override
    public boolean supportsStoredFunctionsUsingCallSyntax() throws SQLException {
        return false;
    }

    @Override
    public boolean autoCommitFailureClosesAllResultSets() throws SQLException {
        return false;
    }

    @Override
    public @Nullable ResultSet getClientInfoProperties() throws SQLException {
        throw Errors.unsupported("getClientInfoProperties");
    }

    @Override
    public @Nullable ResultSet getFunctions(String p0, String p1, String p2) throws SQLException {
        throw Errors.unsupported("getFunctions");
    }

    @Override
    public @Nullable ResultSet getFunctionColumns(String p0, String p1, String p2, String p3) throws SQLException {
        throw Errors.unsupported("getFunctionColumns");
    }

    @Override
    public @Nullable ResultSet getPseudoColumns(String p0, String p1, String p2, String p3) throws SQLException {
        throw Errors.unsupported("getPseudoColumns");
    }

    @Override
    public boolean generatedKeyAlwaysReturned() throws SQLException {
        return false;
    }
}
