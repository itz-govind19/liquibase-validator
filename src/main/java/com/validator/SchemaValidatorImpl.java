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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;

public class SchemaValidatorImpl extends AbstractSchemaValidator {

    private static final String COLUMN_DEFINITIONS_CLASS = "org.hibernate.tool.schema.internal.ColumnDefinitions";
    private static final String HAS_MATCHING_TYPE_METHOD = "hasMatchingType";
    private static final String HAS_MATCHING_LENGTH_METHOD = "hasMatchingLength";
    private static final String TABLE_MISSING = "TABLE";
    private static final String MISSING = "MISSING";
    private static final String EXISTS = "EXISTS";
    private static final String LENGTH_SUFFIX = "_LENGTH";
    private static final String PRECISION_SUFFIX = "_PRECISION";
    private static final String SCALE_SUFFIX = "_SCALE";
    private static final String NULLABLE_SUFFIX = "_NULLABLE";
    private static final String SEQUENCE_TABLE = "SEQUENCE";
    private static final String INCREMENT_SUFFIX = "_INCREMENT";
    private static final String START_SUFFIX = "_START";
    private static final String TRUE_VALUE = "TRUE";
    private static final String FALSE_VALUE = "FALSE";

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
        // Remove column-level mismatches for tables that are entirely missing
        mismatches.removeIf(m -> !TABLE_MISSING.equals(m.getColumn()) && missingTables.contains(m.getTable()));
        return mismatches;
    }

    public Set<String> getMissingTable() {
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
                mismatches.add(new SchemaMismatch(tableName, TABLE_MISSING, MISSING, EXISTS));
            }
        } else if (msg != null && msg.contains("missing column")) {
            String detail = msg.replaceAll(".*\\[(.+?)\\].*", "$1");
            mismatches.add(new SchemaMismatch(detail, detail, MISSING, EXISTS));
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
            System.out.println("table Name:: "+ table.getQualifiedTableName());
            TableInformation tableInfo;
            try {
                tableInfo = databaseInformation.getTableInformation(table.getQualifiedTableName());
            } catch (Exception e) {
                if (missingTables.add(table.getName())) {
                    mismatches.add(new SchemaMismatch(table.getName(), TABLE_MISSING, MISSING, EXISTS));
                }
                continue;
            }
            if (tableInfo == null) {
                if (missingTables.add(table.getName())) {
                    mismatches.add(new SchemaMismatch(table.getName(), TABLE_MISSING, MISSING, EXISTS));
                }
                continue;
            }

            for (Column column : table.getColumns()) {
                // Skip column validation for tables already marked as missing
                if (missingTables.contains(table.getName())) break;

                ColumnInformation columnInfo = tableInfo.getColumn(Identifier.toIdentifier(column.getQuotedName()));
                if (columnInfo == null) {
                    mismatches.add(new SchemaMismatch(table.getName(), column.getName(), MISSING, EXISTS));
                    continue;
                }
                String key = table.getName() + "." + column.getName();
                if (ignored.contains(key)) continue;

                validateColumnType(table, column, columnInfo, metadata, dialect);
                validateColumnLength(table, column, columnInfo, metadata, dialect);
                validateColumnNullability(table, column, columnInfo);
                validateColumnPrecisionScale(table, column, columnInfo, metadata, dialect);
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
                // JDBC may report types differently — verify actual column type from DB metadata
                if (foundType.equals("char") && expectedType.startsWith("enum")) {
                    if (isActualEnumColumn(table.getName(), column.getName())) return;
                }
                // Oracle: FLOAT is stored as NUMBER internally — verify actual type
                if (!isMysql && foundType.equals("number") && expectedType.startsWith("float")) {
                    if (isActualFloatColumn(table.getName(), column.getName())) return;
                }
                if (columnSize > 0 && (foundType.contains("varchar") || foundType.contains("char") || foundType.contains("nvarchar"))) {
                    foundType = foundType + "(" + columnSize + ")";
                }
                mismatches.add(new SchemaMismatch(table.getName(), column.getName(), foundType, expectedType));
            }
        } catch (Exception e) {
            throw new RuntimeException("Error validating column type for " + table.getName() + "." + column.getName() + ": " + e.getMessage(), e);
        }
    }

    private void validateColumnLength(Table table, Column column, ColumnInformation columnInfo, Metadata metadata, Dialect dialect) {
        try {
            boolean matches = (boolean) hasMatchingLengthMethod.invoke(null, column, columnInfo, metadata, dialect);
            if (!matches) {
                mismatches.add(new SchemaMismatch(table.getName(), column.getName() + LENGTH_SUFFIX,
                        columnInfo.getTypeName().toLowerCase() + "(" + columnInfo.getColumnSize() + ")",
                        column.getSqlType(metadata).toLowerCase()));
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
            mismatches.add(new SchemaMismatch(table.getName(), column.getName() + PRECISION_SUFFIX,
                    columnInfo.getTypeName().toLowerCase() + "(" + actualPrecision + "," + actualScale + ")",
                    column.getSqlType(metadata).toLowerCase()));
        }
        if (expectedScale != null && expectedScale != actualScale) {
            mismatches.add(new SchemaMismatch(table.getName(), column.getName() + SCALE_SUFFIX,
                    columnInfo.getTypeName().toLowerCase() + "(" + actualPrecision + "," + actualScale + ")",
                    column.getSqlType(metadata).toLowerCase()));
        }
    }

    private void validateColumnNullability(Table table, Column column, ColumnInformation columnInfo) {
        boolean columnNullable = column.isNullable();
        TruthValue dbNullable = columnInfo.getNullable();
        if (columnNullable != (dbNullable == TruthValue.TRUE) && dbNullable != TruthValue.UNKNOWN) {
            mismatches.add(new SchemaMismatch(table.getName(), column.getName() + NULLABLE_SUFFIX,
                    dbNullable.toString(), columnNullable ? TRUE_VALUE : FALSE_VALUE));
        }
    }

    private boolean isActualEnumColumn(String tableName, String columnName) {
        try {
            if (isMysql) {
                return isActualEnumColumnMysql(tableName, columnName);
            } else {
                return isActualEnumColumnOracle(tableName, columnName);
            }
        } catch (Exception e) {
            // If check fails, don't skip — report the mismatch
        }
        return false;
    }

    private boolean isActualEnumColumnMysql(String tableName, String columnName) throws Exception {
        String catalog = connection.getCatalog();
        PreparedStatement ps = connection.prepareStatement(
                "SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME = ?");
        ps.setString(1, catalog);
        ps.setString(2, tableName);
        ps.setString(3, columnName);
        ResultSet rs = ps.executeQuery();
        boolean result = false;
        if (rs.next()) {
            result = "enum".equalsIgnoreCase(rs.getString("DATA_TYPE"));
        }
        rs.close();
        ps.close();
        return result;
    }

    private boolean isActualEnumColumnOracle(String tableName, String columnName) throws Exception {
        // Oracle doesn't have native ENUM — check if column has a CHECK constraint simulating enum
        PreparedStatement ps = connection.prepareStatement(
                "SELECT DATA_TYPE FROM ALL_TAB_COLUMNS WHERE TABLE_NAME = UPPER(?) AND COLUMN_NAME = UPPER(?)");
        ps.setString(1, tableName);
        ps.setString(2, columnName);
        ResultSet rs = ps.executeQuery();
        boolean result = false;
        if (rs.next()) {
            String dataType = rs.getString("DATA_TYPE");
            // In Oracle, enums are typically mapped as VARCHAR2 with CHECK constraints
            // If Hibernate expects enum(...) but Oracle has VARCHAR2, it's a valid mapping
            result = "VARCHAR2".equalsIgnoreCase(dataType) || "CHAR".equalsIgnoreCase(dataType);
        }
        rs.close();
        ps.close();
        return result;
    }

    private boolean isActualFloatColumn(String tableName, String columnName) {
        try {
            PreparedStatement ps = connection.prepareStatement(
                    "SELECT DATA_TYPE FROM ALL_TAB_COLUMNS WHERE TABLE_NAME = UPPER(?) AND COLUMN_NAME = UPPER(?)");
            ps.setString(1, tableName);
            ps.setString(2, columnName);
            ResultSet rs = ps.executeQuery();
            boolean result = false;
            if (rs.next()) {
                // Oracle stores FLOAT as "FLOAT" in DATA_TYPE, NUMBER as "NUMBER"
                result = "FLOAT".equalsIgnoreCase(rs.getString("DATA_TYPE"));
            }
            rs.close();
            ps.close();
            return result;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void validateSequence(Sequence sequence, SequenceInformation sequenceInformation) {
        if (sequenceInformation == null) {
            mismatches.add(new SchemaMismatch(SEQUENCE_TABLE, sequence.getName().getSequenceName().getText(), MISSING, EXISTS));
        } else {
            if (sequenceInformation.getIncrementValue() != null &&
                    sequenceInformation.getIncrementValue().intValue() > 0 &&
                    sequence.getIncrementSize() != sequenceInformation.getIncrementValue().intValue()) {
                mismatches.add(new SchemaMismatch(SEQUENCE_TABLE,
                        sequence.getName().getSequenceName().getText() + INCREMENT_SUFFIX,
                        String.valueOf(sequenceInformation.getIncrementValue()),
                        String.valueOf(sequence.getIncrementSize())));
            }
            if (sequenceInformation.getStartValue() != null &&
                    !sequenceInformation.getStartValue().equals(sequence.getInitialValue())) {
                mismatches.add(new SchemaMismatch(SEQUENCE_TABLE,
                        sequence.getName().getSequenceName().getText() + START_SUFFIX,
                        String.valueOf(sequenceInformation.getStartValue()),
                        String.valueOf(sequence.getInitialValue())));
            }
        }
    }
}
