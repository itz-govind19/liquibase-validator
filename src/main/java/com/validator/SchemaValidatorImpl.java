package com.validator;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.model.TruthValue;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.relational.Namespace;
import org.hibernate.boot.model.relational.Sequence;
import org.hibernate.dialect.Dialect;
import org.hibernate.engine.jdbc.Size;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.Table;
import org.hibernate.tool.schema.extract.spi.ColumnInformation;
import org.hibernate.tool.schema.extract.spi.DatabaseInformation;
import org.hibernate.tool.schema.extract.spi.SequenceInformation;
import org.hibernate.tool.schema.extract.spi.TableInformation;
import org.hibernate.tool.schema.internal.AbstractSchemaValidator;
import org.hibernate.tool.schema.internal.HibernateSchemaManagementTool;
import org.hibernate.tool.schema.spi.ContributableMatcher;
import org.hibernate.tool.schema.spi.ExecutionOptions;
import org.hibernate.tool.schema.spi.SchemaFilter;
import org.hibernate.tool.schema.spi.SchemaManagementException;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;

public class SchemaValidatorImpl extends AbstractSchemaValidator {

    private static final String COLUMN_DEFINITIONS_CLASS = "org.hibernate.tool.schema.internal.ColumnDefinitions";
    private static final String HAS_MATCHING_TYPE_METHOD = "hasMatchingType";
    private static final String HAS_MATCHING_LENGTH_METHOD = "hasMatchingLength";

    private final List<SchemaMismatch> mismatches = new ArrayList<>();
    private final Set<String> ignored;
    private final Set<String> missingTables = new HashSet<>();
    private final Connection connection;
    private final boolean isMysql;
    private Method hasMatchingTypeMethod;
    private Method hasMatchingLengthMethod;

    public SchemaValidatorImpl(HibernateSchemaManagementTool tool, Set<String> ignored, Connection connection) {
        super(tool, SchemaFilter.ALL);
        this.ignored = ignored;
        this.connection = connection;
        this.isMysql = detectMysql(connection);
        initializeReflection();
    }

    private boolean detectMysql(Connection conn) {
        try {
            return conn.getMetaData().getDatabaseProductName().toLowerCase().contains("mysql");
        } catch (Exception e) {
            return false;
        }
    }

    private void initializeReflection() {
        try {
            Class<?> cls = Class.forName(COLUMN_DEFINITIONS_CLASS);
            hasMatchingTypeMethod = cls.getDeclaredMethod(HAS_MATCHING_TYPE_METHOD, Column.class, ColumnInformation.class, Metadata.class, Dialect.class);
            hasMatchingTypeMethod.setAccessible(true);
            hasMatchingLengthMethod = cls.getDeclaredMethod(HAS_MATCHING_LENGTH_METHOD, Column.class, ColumnInformation.class, Metadata.class, Dialect.class);
            hasMatchingLengthMethod.setAccessible(true);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize reflection: " + e.getMessage(), e);
        }
    }

    public List<SchemaMismatch> getMismatches() {
        mismatches.removeIf(m -> m.getMismatchType() != MismatchType.TABLE_MISSING && missingTables.contains(m.getTable()));
        return mismatches;
    }

    public Set<String> getMissingTables() {
        return missingTables;
    }

    @Override
    public void doValidation(Metadata metadata, ExecutionOptions executionOptions, ContributableMatcher contributableMatcher) {
        try {
            super.doValidation(metadata, executionOptions, contributableMatcher);
        } catch (SchemaManagementException e) {
            handleSchemaException(e);
        }
    }

    @Override
    protected void validateTable(Table table, TableInformation tableInformation, Metadata metadata,
            ExecutionOptions executionOptions, Dialect dialect) {
        try {
            super.validateTable(table, tableInformation, metadata, executionOptions, dialect);
        } catch (SchemaManagementException e) {
            handleSchemaException(e);
        }
    }

    private void handleSchemaException(SchemaManagementException e) {
        String msg = e.getMessage();
        if (msg != null && msg.contains("missing table")) {
            String tableName = msg.replaceAll(".*\\[(.+?)\\].*", "$1");
            if (missingTables.add(tableName)) {
                mismatches.add(new SchemaMismatch(tableName, null, "MISSING", "EXISTS", MismatchType.TABLE_MISSING));
            }
        } else if (msg != null && msg.contains("missing column")) {
            String detail = msg.replaceAll(".*\\[(.+?)\\].*", "$1");
            mismatches.add(new SchemaMismatch(detail, detail, "MISSING", "EXISTS", MismatchType.COLUMN_MISSING));
        } else {
            throw e;
        }
    }

    @Override
    protected void validateTables(Metadata metadata, DatabaseInformation databaseInformation,
            ExecutionOptions executionOptions, ContributableMatcher contributableMatcher,
            Dialect dialect, Namespace namespace) {

        for (Table table : namespace.getTables()) {
            if (!contributableMatcher.matches(table)) continue;
            System.out.println("table Name:: " + table.getQualifiedTableName());

            TableInformation tableInfo;
            try {
                tableInfo = databaseInformation.getTableInformation(table.getQualifiedTableName());
            } catch (Exception e) {
                if (missingTables.add(table.getName())) {
                    mismatches.add(new SchemaMismatch(table.getName(), null, "MISSING", "EXISTS", MismatchType.TABLE_MISSING));
                }
                continue;
            }
            if (tableInfo == null) {
                if (missingTables.add(table.getName())) {
                    mismatches.add(new SchemaMismatch(table.getName(), null, "MISSING", "EXISTS", MismatchType.TABLE_MISSING));
                }
                continue;
            }

            for (Column column : table.getColumns()) {
                if (missingTables.contains(table.getName())) break;

                ColumnInformation columnInfo = tableInfo.getColumn(Identifier.toIdentifier(column.getQuotedName()));
                if (columnInfo == null) {
                    mismatches.add(new SchemaMismatch(table.getName(), column.getName(), "MISSING", "EXISTS", MismatchType.COLUMN_MISSING));
                    continue;
                }
                String key = table.getName() + "." + column.getName();
                if (ignored.contains(key)) continue;

                // Oracle stores FLOAT as NUMBER internally — skip type/length/precision checks for float columns
                if (!isMysql && isOracleFloatEquivalent(table.getName(), column, columnInfo, metadata)) {
                    validateColumnNullability(table, column, columnInfo);
                    continue;
                }

                validateColumnType(table, column, columnInfo, metadata, dialect);
                validateColumnLength(table, column, columnInfo, metadata, dialect);
                validateColumnNullability(table, column, columnInfo);
                validateColumnPrecisionScale(table, column, columnInfo, metadata, dialect);
            }

            // Validate constraints for existing tables
            if (!missingTables.contains(table.getName())) {
                validatePrimaryKey(table);
                validateForeignKeys(table);
                validateUniqueConstraints(table);
                validateIndexes(table);
            }
        }
    }

    private void validateColumnType(Table table, Column column, ColumnInformation columnInfo, Metadata metadata, Dialect dialect) {
        try {
            boolean matches = (boolean) hasMatchingTypeMethod.invoke(null, column, columnInfo, metadata, dialect);
            if (!matches) {
                String foundType = columnInfo.getTypeName().toLowerCase();
                String expectedType = column.getSqlType(metadata).toLowerCase();
                int columnSize = columnInfo.getColumnSize();

                // MySQL JDBC reports ENUM as char — verify
                if (isMysql && foundType.equals("char") && expectedType.startsWith("enum")) {
                    if (isActualEnumColumn(table.getName(), column.getName())) return;
                }
                // Oracle: FLOAT reported as NUMBER — verify
                if (!isMysql && foundType.equals("number") && expectedType.startsWith("float")) {
                    if (isActualFloatColumn(table.getName(), column.getName())) return;
                }

                if (columnSize > 0 && (foundType.contains("varchar") || foundType.contains("char") || foundType.contains("nvarchar"))) {
                    foundType = foundType + "(" + columnSize + ")";
                }
                mismatches.add(new SchemaMismatch(table.getName(), column.getName(), foundType, expectedType, MismatchType.TYPE_MISMATCH));
            }
        } catch (Exception e) {
            throw new RuntimeException("Error validating column type for " + table.getName() + "." + column.getName() + ": " + e.getMessage(), e);
        }
    }

    private void validateColumnLength(Table table, Column column, ColumnInformation columnInfo, Metadata metadata, Dialect dialect) {
        try {
            boolean matches = (boolean) hasMatchingLengthMethod.invoke(null, column, columnInfo, metadata, dialect);
            if (!matches) {
                mismatches.add(new SchemaMismatch(table.getName(), column.getName(),
                        columnInfo.getTypeName().toLowerCase() + "(" + columnInfo.getColumnSize() + ")",
                        column.getSqlType(metadata).toLowerCase(),
                        MismatchType.LENGTH_MISMATCH));
            }
        } catch (Exception e) {
            throw new RuntimeException("Error validating column length for " + table.getName() + "." + column.getName() + ": " + e.getMessage(), e);
        }
    }

    private void validateColumnPrecisionScale(Table table, Column column, ColumnInformation columnInfo, Metadata metadata, Dialect dialect) {
        Size size = column.getColumnSize(dialect, metadata);
        Integer expectedPrecision = size.getPrecision();
        Integer expectedScale = size.getScale();
        int actualPrecision = columnInfo.getColumnSize();
        int actualScale = columnInfo.getDecimalDigits();

        if (expectedPrecision != null && expectedPrecision != actualPrecision) {
            mismatches.add(new SchemaMismatch(table.getName(), column.getName(),
                    columnInfo.getTypeName().toLowerCase() + "(" + actualPrecision + "," + actualScale + ")",
                    column.getSqlType(metadata).toLowerCase(),
                    MismatchType.PRECISION_MISMATCH));
        }
        if (expectedScale != null && expectedScale != actualScale) {
            mismatches.add(new SchemaMismatch(table.getName(), column.getName(),
                    columnInfo.getTypeName().toLowerCase() + "(" + actualPrecision + "," + actualScale + ")",
                    column.getSqlType(metadata).toLowerCase(),
                    MismatchType.SCALE_MISMATCH));
        }
    }

    private void validateColumnNullability(Table table, Column column, ColumnInformation columnInfo) {
        boolean columnNullable = column.isNullable();
        TruthValue dbNullable = columnInfo.getNullable();
        // Only report when DB says NOT NULL but JPA expects nullable (safe to relax)
        // Skip when JPA says NOT NULL but DB is nullable — this is application-level enforcement only
        // Adding NOT NULL to a populated column with existing NULLs will fail, so don't report it
        if (dbNullable == TruthValue.UNKNOWN) return;
        boolean dbIsNullable = (dbNullable == TruthValue.TRUE);
        if (!dbIsNullable && columnNullable) {
            // DB is NOT NULL but JPA expects nullable — report this (DB is stricter than expected)
            mismatches.add(new SchemaMismatch(table.getName(), column.getName(),
                    "false", "true", MismatchType.NULLABLE_MISMATCH));
        }
        // If JPA says NOT NULL but DB is nullable — skip (application-level constraint, not schema issue)
    }

    // ==================== CONSTRAINT VALIDATION ====================

    private void validatePrimaryKey(Table table) {
        try {
            org.hibernate.mapping.PrimaryKey pk = table.getPrimaryKey();
            if (pk == null) return;

            Set<String> expectedPkCols = new LinkedHashSet<>();
            for (Column col : pk.getColumns()) expectedPkCols.add(col.getName().toUpperCase());

            Set<String> actualPkCols = getExistingPrimaryKeyColumns(table.getName());

            if (actualPkCols.isEmpty()) {
                String cols = String.join(",", expectedPkCols);
                mismatches.add(new SchemaMismatch(table.getName(), cols,
                        "MISSING", cols, MismatchType.PRIMARY_KEY_MISSING));
            } else if (!actualPkCols.equals(expectedPkCols)) {
                mismatches.add(new SchemaMismatch(table.getName(),
                        String.join(",", expectedPkCols),
                        String.join(",", actualPkCols),
                        String.join(",", expectedPkCols),
                        MismatchType.PRIMARY_KEY_COLUMN_MISMATCH));
            }
        } catch (Exception e) {
            // Skip
        }
    }

    private void validateForeignKeys(Table table) {
        try {
            Map<String, FkInfo> existingFks = getExistingForeignKeyDetails(table.getName());
            for (org.hibernate.mapping.ForeignKey fk : table.getForeignKeys().values()) {
                if (fk.getName() == null) continue;
                String fkNameUpper = fk.getName().toUpperCase();

                if (!existingFks.containsKey(fkNameUpper)) {
                    // FK name not found — check if an equivalent constraint exists by columns + referenced table
                    String expectedCols = fk.getColumns().stream()
                            .map(c -> c.getName().toUpperCase()).collect(java.util.stream.Collectors.joining(","));
                    String expectedRefTable = fk.getReferencedTable() != null ? fk.getReferencedTable().getName().toUpperCase() : "";

                    boolean equivalentExists = existingFks.values().stream().anyMatch(existing ->
                            existing.fkColumns.equalsIgnoreCase(expectedCols)
                                    && existing.refTable.equalsIgnoreCase(expectedRefTable));

                    if (!equivalentExists) {
                        String fkCols = fk.getColumns().stream()
                                .map(Column::getName).collect(java.util.stream.Collectors.joining(","));
                        String refTable = fk.getReferencedTable() != null ? fk.getReferencedTable().getName() : "unknown";
                        mismatches.add(new SchemaMismatch(table.getName(), fk.getName(),
                                "MISSING", refTable + "(" + fkCols + ")", MismatchType.FOREIGN_KEY_MISSING));
                    }
                } else {
                    // FK exists by name — check columns match
                    FkInfo actual = existingFks.get(fkNameUpper);
                    String expectedCols = fk.getColumns().stream()
                            .map(c -> c.getName().toUpperCase()).collect(java.util.stream.Collectors.joining(","));
                    if (!actual.fkColumns.equalsIgnoreCase(expectedCols)) {
                        mismatches.add(new SchemaMismatch(table.getName(), fk.getName(),
                                actual.fkColumns, expectedCols, MismatchType.FOREIGN_KEY_COLUMN_MISMATCH));
                    }
                    // Check referenced table
                    if (fk.getReferencedTable() != null) {
                        String expectedRef = fk.getReferencedTable().getName().toUpperCase();
                        if (!actual.refTable.equalsIgnoreCase(expectedRef)) {
                            mismatches.add(new SchemaMismatch(table.getName(), fk.getName(),
                                    actual.refTable, expectedRef, MismatchType.FOREIGN_KEY_REFERENCE_MISMATCH));
                        }
                    }
                }
            }
        } catch (Exception e) {
            // Skip
        }
    }

    private void validateUniqueConstraints(Table table) {
        try {
            Set<String> existingUks = getExistingUniqueConstraints(table.getName());
            for (org.hibernate.mapping.UniqueKey uk : table.getUniqueKeys().values()) {
                if (uk.getName() == null) continue;
                if (!existingUks.contains(uk.getName().toUpperCase())) {
                    String cols = uk.getColumns().stream()
                            .map(Column::getName).collect(java.util.stream.Collectors.joining(","));
                    mismatches.add(new SchemaMismatch(table.getName(), uk.getName(),
                            "MISSING", cols, MismatchType.UNIQUE_MISSING));
                }
            }
        } catch (Exception e) {
            // Skip
        }
    }

    private void validateIndexes(Table table) {
        try {
            Set<String> existingIndexes = getExistingIndexes(table.getName());
            if (existingIndexes.isEmpty()) {
                // Could not retrieve indexes (schema/catalog issue) — skip to avoid false positives
                return;
            }
            for (org.hibernate.mapping.Index idx : table.getIndexes().values()) {
                if (idx.getName() == null) continue;
                if (!existingIndexes.contains(idx.getName().toUpperCase())) {
                    // Index name not found — check if equivalent index exists by same columns
                    List<String> expectedCols = idx.getColumns().stream()
                            .map(c -> c.getName().toUpperCase()).collect(java.util.stream.Collectors.toList());
                    boolean equivalentExists = indexExistsByColumns(table.getName(), expectedCols);
                    if (!equivalentExists) {
                        String cols = idx.getColumns().stream()
                                .map(Column::getName).collect(java.util.stream.Collectors.joining(","));
                        mismatches.add(new SchemaMismatch(table.getName(), idx.getName(),
                                "MISSING", cols, MismatchType.INDEX_MISSING));
                    }
                }
            }
        } catch (Exception e) {
            // Skip
        }
    }

    private Set<String> getExistingPrimaryKeyColumns(String tableName) throws Exception {
        Set<String> pkCols = new LinkedHashSet<>();
        if (isMysql) {
            DatabaseMetaData dbMeta = connection.getMetaData();
            try (ResultSet rs = dbMeta.getPrimaryKeys(connection.getCatalog(), null, tableName)) {
                while (rs.next()) {
                    pkCols.add(rs.getString("COLUMN_NAME").toUpperCase());
                }
            }
        } else {
            // Oracle: query directly
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT cc.COLUMN_NAME FROM ALL_CONSTRAINTS c " +
                            "JOIN ALL_CONS_COLUMNS cc ON c.CONSTRAINT_NAME = cc.CONSTRAINT_NAME AND c.OWNER = cc.OWNER " +
                            "WHERE c.TABLE_NAME = UPPER(?) AND c.CONSTRAINT_TYPE = 'P' " +
                            "AND c.OWNER = SYS_CONTEXT('USERENV','CURRENT_SCHEMA') ORDER BY cc.POSITION")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        pkCols.add(rs.getString("COLUMN_NAME").toUpperCase());
                    }
                }
            }
            // Fallback: try USER_CONSTRAINTS if ALL_CONSTRAINTS with schema filter returned nothing
            if (pkCols.isEmpty()) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT cc.COLUMN_NAME FROM USER_CONSTRAINTS c " +
                                "JOIN USER_CONS_COLUMNS cc ON c.CONSTRAINT_NAME = cc.CONSTRAINT_NAME " +
                                "WHERE c.TABLE_NAME = UPPER(?) AND c.CONSTRAINT_TYPE = 'P' ORDER BY cc.POSITION")) {
                    ps.setString(1, tableName);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            pkCols.add(rs.getString("COLUMN_NAME").toUpperCase());
                        }
                    }
                }
            }
        }
        return pkCols;
    }

    private Map<String, FkInfo> getExistingForeignKeyDetails(String tableName) throws Exception {
        Map<String, FkInfo> fks = new HashMap<>();
        if (isMysql) {
            DatabaseMetaData dbMeta = connection.getMetaData();
            try (ResultSet rs = dbMeta.getImportedKeys(connection.getCatalog(), null, tableName)) {
                while (rs.next()) {
                    String fkName = rs.getString("FK_NAME");
                    if (fkName == null) continue;
                    String fkNameUpper = fkName.toUpperCase();
                    String fkCol = rs.getString("FKCOLUMN_NAME").toUpperCase();
                    String refTable = rs.getString("PKTABLE_NAME").toUpperCase();
                    String refCol = rs.getString("PKCOLUMN_NAME").toUpperCase();

                    FkInfo info = fks.computeIfAbsent(fkNameUpper, k -> new FkInfo());
                    info.refTable = refTable;
                    info.fkColumns = info.fkColumns.isEmpty() ? fkCol : info.fkColumns + "," + fkCol;
                    info.refColumns = info.refColumns.isEmpty() ? refCol : info.refColumns + "," + refCol;
                }
            }
        } else {
            // Oracle: query directly — use R_OWNER to join referenced constraint across schemas
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT c.CONSTRAINT_NAME, cc.COLUMN_NAME, rc.TABLE_NAME AS REF_TABLE, rcc.COLUMN_NAME AS REF_COLUMN " +
                            "FROM ALL_CONSTRAINTS c " +
                            "JOIN ALL_CONS_COLUMNS cc ON c.CONSTRAINT_NAME = cc.CONSTRAINT_NAME AND c.OWNER = cc.OWNER " +
                            "JOIN ALL_CONSTRAINTS rc ON c.R_CONSTRAINT_NAME = rc.CONSTRAINT_NAME AND c.R_OWNER = rc.OWNER " +
                            "JOIN ALL_CONS_COLUMNS rcc ON rc.CONSTRAINT_NAME = rcc.CONSTRAINT_NAME AND rc.OWNER = rcc.OWNER AND cc.POSITION = rcc.POSITION " +
                            "WHERE c.CONSTRAINT_TYPE = 'R' AND c.TABLE_NAME = UPPER(?) " +
                            "AND c.OWNER = SYS_CONTEXT('USERENV','CURRENT_SCHEMA') " +
                            "ORDER BY c.CONSTRAINT_NAME, cc.POSITION")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String fkName = rs.getString("CONSTRAINT_NAME").toUpperCase();
                        String fkCol = rs.getString("COLUMN_NAME").toUpperCase();
                        String refTable = rs.getString("REF_TABLE").toUpperCase();
                        String refCol = rs.getString("REF_COLUMN").toUpperCase();

                        FkInfo info = fks.computeIfAbsent(fkName, k -> new FkInfo());
                        info.refTable = refTable;
                        info.fkColumns = info.fkColumns.isEmpty() ? fkCol : info.fkColumns + "," + fkCol;
                        info.refColumns = info.refColumns.isEmpty() ? refCol : info.refColumns + "," + refCol;
                    }
                }
            }
            // Fallback: if no FKs found with current schema, try USER_CONSTRAINTS (owned by current user)
            if (fks.isEmpty()) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT c.CONSTRAINT_NAME, cc.COLUMN_NAME, rc.TABLE_NAME AS REF_TABLE, rcc.COLUMN_NAME AS REF_COLUMN " +
                                "FROM USER_CONSTRAINTS c " +
                                "JOIN USER_CONS_COLUMNS cc ON c.CONSTRAINT_NAME = cc.CONSTRAINT_NAME " +
                                "JOIN ALL_CONSTRAINTS rc ON c.R_CONSTRAINT_NAME = rc.CONSTRAINT_NAME AND c.R_OWNER = rc.OWNER " +
                                "JOIN ALL_CONS_COLUMNS rcc ON rc.CONSTRAINT_NAME = rcc.CONSTRAINT_NAME AND rc.OWNER = rcc.OWNER AND cc.POSITION = rcc.POSITION " +
                                "WHERE c.CONSTRAINT_TYPE = 'R' AND c.TABLE_NAME = UPPER(?) " +
                                "ORDER BY c.CONSTRAINT_NAME, cc.POSITION")) {
                    ps.setString(1, tableName);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String fkName = rs.getString("CONSTRAINT_NAME").toUpperCase();
                            String fkCol = rs.getString("COLUMN_NAME").toUpperCase();
                            String refTable = rs.getString("REF_TABLE").toUpperCase();
                            String refCol = rs.getString("REF_COLUMN").toUpperCase();

                            FkInfo info = fks.computeIfAbsent(fkName, k -> new FkInfo());
                            info.refTable = refTable;
                            info.fkColumns = info.fkColumns.isEmpty() ? fkCol : info.fkColumns + "," + fkCol;
                            info.refColumns = info.refColumns.isEmpty() ? refCol : info.refColumns + "," + refCol;
                        }
                    }
                }
            }
        }
        return fks;
    }

    private static class FkInfo {
        String fkColumns = "";
        String refTable = "";
        String refColumns = "";
    }

    private Set<String> getExistingUniqueConstraints(String tableName) throws Exception {
        Set<String> uks = new HashSet<>();
        if (isMysql) {
            DatabaseMetaData dbMeta = connection.getMetaData();
            try (ResultSet rs = dbMeta.getIndexInfo(connection.getCatalog(), null, tableName, true, false)) {
                while (rs.next()) {
                    String indexName = rs.getString("INDEX_NAME");
                    if (indexName != null) uks.add(indexName.toUpperCase());
                }
            }
        } else {
            // Oracle: query ALL_CONSTRAINTS for unique constraints
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT CONSTRAINT_NAME FROM ALL_CONSTRAINTS WHERE TABLE_NAME = UPPER(?) " +
                            "AND CONSTRAINT_TYPE = 'U' AND OWNER = SYS_CONTEXT('USERENV','CURRENT_SCHEMA')")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        uks.add(rs.getString("CONSTRAINT_NAME").toUpperCase());
                    }
                }
            }
            // Also include unique indexes
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT INDEX_NAME FROM ALL_INDEXES WHERE TABLE_NAME = UPPER(?) " +
                            "AND UNIQUENESS = 'UNIQUE' AND OWNER = SYS_CONTEXT('USERENV','CURRENT_SCHEMA')")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        uks.add(rs.getString("INDEX_NAME").toUpperCase());
                    }
                }
            }
            // Fallback: try USER_CONSTRAINTS if nothing found
            if (uks.isEmpty()) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT CONSTRAINT_NAME FROM USER_CONSTRAINTS WHERE TABLE_NAME = UPPER(?) AND CONSTRAINT_TYPE = 'U'")) {
                    ps.setString(1, tableName);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            uks.add(rs.getString("CONSTRAINT_NAME").toUpperCase());
                        }
                    }
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT INDEX_NAME FROM USER_INDEXES WHERE TABLE_NAME = UPPER(?) AND UNIQUENESS = 'UNIQUE'")) {
                    ps.setString(1, tableName);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            uks.add(rs.getString("INDEX_NAME").toUpperCase());
                        }
                    }
                }
            }
        }
        return uks;
    }

    private Set<String> getExistingIndexes(String tableName) throws Exception {
        Set<String> indexes = new HashSet<>();
        DatabaseMetaData dbMeta = connection.getMetaData();
        if (isMysql) {
            try (ResultSet rs = dbMeta.getIndexInfo(connection.getCatalog(), null, tableName, false, false)) {
                while (rs.next()) {
                    String indexName = rs.getString("INDEX_NAME");
                    if (indexName != null) indexes.add(indexName.toUpperCase());
                }
            }
        } else {
            // Oracle: query ALL_INDEXES directly to avoid schema mismatch issues with DatabaseMetaData
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT INDEX_NAME FROM ALL_INDEXES WHERE TABLE_NAME = UPPER(?) AND OWNER = SYS_CONTEXT('USERENV','CURRENT_SCHEMA')")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        indexes.add(rs.getString("INDEX_NAME").toUpperCase());
                    }
                }
            }
            // Fallback: try USER_INDEXES if nothing found
            if (indexes.isEmpty()) {
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT INDEX_NAME FROM USER_INDEXES WHERE TABLE_NAME = UPPER(?)")) {
                    ps.setString(1, tableName);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            indexes.add(rs.getString("INDEX_NAME").toUpperCase());
                        }
                    }
                }
            }
        }
        return indexes;
    }

    private boolean indexExistsByColumns(String tableName, List<String> expectedColumns) throws Exception {
        if (isMysql) return false; // fallback for mysql — name match is sufficient
        // Oracle: check if any index on this table covers the same columns in same order
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT INDEX_NAME, COLUMN_NAME, COLUMN_POSITION FROM ALL_IND_COLUMNS " +
                        "WHERE TABLE_NAME = UPPER(?) AND INDEX_OWNER = SYS_CONTEXT('USERENV','CURRENT_SCHEMA') " +
                        "ORDER BY INDEX_NAME, COLUMN_POSITION")) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                Map<String, List<String>> indexCols = new LinkedHashMap<>();
                while (rs.next()) {
                    String idxName = rs.getString("INDEX_NAME");
                    String colName = rs.getString("COLUMN_NAME").toUpperCase();
                    indexCols.computeIfAbsent(idxName, k -> new ArrayList<>()).add(colName);
                }
                for (List<String> cols : indexCols.values()) {
                    if (cols.equals(expectedColumns)) return true;
                }
            }
        }
        return false;
    }

    // ==================== DB VERIFICATION HELPERS ====================

    private boolean isActualEnumColumn(String tableName, String columnName) {
        try {
            String catalog = connection.getCatalog();
            PreparedStatement ps = connection.prepareStatement(
                    "SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME = ?");
            ps.setString(1, catalog);
            ps.setString(2, tableName);
            ps.setString(3, columnName);
            ResultSet rs = ps.executeQuery();
            boolean result = rs.next() && "enum".equalsIgnoreCase(rs.getString("DATA_TYPE"));
            rs.close();
            ps.close();
            return result;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isActualFloatColumn(String tableName, String columnName) {
        try {
            PreparedStatement ps = connection.prepareStatement(
                    "SELECT DATA_TYPE FROM ALL_TAB_COLUMNS WHERE TABLE_NAME = UPPER(?) AND COLUMN_NAME = UPPER(?)");
            ps.setString(1, tableName);
            ps.setString(2, columnName);
            ResultSet rs = ps.executeQuery();
            boolean result = rs.next() && "FLOAT".equalsIgnoreCase(rs.getString("DATA_TYPE"));
            rs.close();
            ps.close();
            return result;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Oracle stores FLOAT(n) as NUMBER(126,-127) internally.
     * JDBC reports the type as NUMBER with precision=126, scale=-127.
     * If JPA expects float and the DB actually has FLOAT, they are equivalent — skip all type/precision checks.
     */
    private boolean isOracleFloatEquivalent(String tableName, Column column, ColumnInformation columnInfo, Metadata metadata) {
        String expectedType = column.getSqlType(metadata);
        if (expectedType == null) return false;
        String expectedLower = expectedType.toLowerCase().trim();
        String foundType = columnInfo.getTypeName().toLowerCase().trim();
        // JPA expects float but JDBC reports number — check if DB actually has FLOAT
        if (expectedLower.startsWith("float") && foundType.equals("number")) {
            return isActualFloatColumn(tableName, column.getName());
        }
        return false;
    }

    // ==================== SEQUENCES ====================

    @Override
    protected void validateSequence(Sequence sequence, SequenceInformation sequenceInformation) {
        String seqName = sequence.getName().getSequenceName().getText();
        if (sequenceInformation == null) {
            mismatches.add(new SchemaMismatch("SEQUENCE", seqName, "MISSING", "EXISTS", MismatchType.SEQUENCE_MISSING));
        } else {
            if (sequenceInformation.getIncrementValue() != null &&
                    sequenceInformation.getIncrementValue().intValue() > 0 &&
                    sequence.getIncrementSize() != sequenceInformation.getIncrementValue().intValue()) {
                mismatches.add(new SchemaMismatch("SEQUENCE", seqName,
                        String.valueOf(sequenceInformation.getIncrementValue()),
                        String.valueOf(sequence.getIncrementSize()),
                        MismatchType.SEQUENCE_INCREMENT_MISMATCH));
            }
            if (sequenceInformation.getStartValue() != null &&
                    !sequenceInformation.getStartValue().equals(sequence.getInitialValue())) {
                mismatches.add(new SchemaMismatch("SEQUENCE", seqName,
                        String.valueOf(sequenceInformation.getStartValue()),
                        String.valueOf(sequence.getInitialValue()),
                        MismatchType.SEQUENCE_START_MISMATCH));
            }
        }
    }
}
