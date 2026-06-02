package com.validator;

import java.io.FileWriter;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.hibernate.boot.Metadata;
import org.hibernate.boot.model.TruthValue;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.PrimaryKey;
import org.hibernate.mapping.Table;

public class SchemaReportReader {

    private static final String MYSQL_DIALECT = "mysql";
    private static final String ORACLE_DIALECT = "oracle";
    private static final String AUTHOR = "Govind Sirsath";
    private static final String CHANGESET_ID_PREFIX = "GS" + new java.text.SimpleDateFormat("ddMMyyyy").format(new java.util.Date()) + "-";
    private static final String CHANGESET_ID_FORMAT = "%04d";
    private static final String SEQUENCE_TABLE = "SEQUENCE";
    private static final String MISSING = "MISSING";
    private static final String TABLE_MISSING = "TABLE";
    private static final String TODAY = new java.text.SimpleDateFormat("yyyy-MM-dd").format(new java.util.Date());

    public static List<SchemaMismatch> getValidRecords(List<SchemaMismatch> list) {
        if (list == null || list.isEmpty()) return list;
        return list.stream().filter(m -> !isIgnorableValue(m.getFound())).collect(Collectors.toList());
    }

    private static boolean isIgnorableValue(String value) {
        if (value == null) return false;
        return value.equalsIgnoreCase("19") || value.equalsIgnoreCase("TRUE") ||
                value.equalsIgnoreCase("FALSE") || value.equalsIgnoreCase("0") || value.equalsIgnoreCase("26");
    }

    public static void writeJson(List<SchemaMismatch> list, String reportFile) {
        try (FileWriter fw = new FileWriter(reportFile)) {
            fw.write("[\n");
            for (int i = 0; i < list.size(); i++) {
                SchemaMismatch m = list.get(i);
                fw.write(String.format("  {\"table\":\"%s\",\"column\":\"%s\",\"found\":\"%s\",\"expected\":\"%s\"}",
                        m.table, m.column, m.found, m.expected));
                if (i < list.size() - 1) fw.write(",");
                fw.write("\n");
            }
            fw.write("]");
            System.out.println("JSON report written to: " + reportFile);
        } catch (Exception e) {
            throw new RuntimeException("Error writing JSON report: " + e.getMessage(), e);
        }
        for (SchemaMismatch m : list) {
            System.out.println(m.table + "." + m.column + " | FOUND=" + m.found + " | EXPECTED=" + m.expected);
        }
    }

    public static void writeChangesetForMysql(List<SchemaMismatch> validRecords, String dbDialect, String changesetFile) {
        writeChangesetForMysql(validRecords, dbDialect, changesetFile, null);
    }

    public static void writeChangesetForMysql(List<SchemaMismatch> validRecords, String dbDialect, String changesetFile, Metadata metadata) {
        if (validRecords == null || validRecords.isEmpty()) { System.out.println("No MySQL changes to write."); return; }
        try (FileWriter fw = new FileWriter(changesetFile)) {
            fw.write("databaseChangeLog:\n");
            fw.write("  - changeSet:\n");
            fw.write("      id: tag-before-schema-fix-" + TODAY + "\n");
            fw.write("      author: " + AUTHOR + "\n");
            fw.write("      changes:\n");
            fw.write("        - tagDatabase:\n");
            fw.write("            tag: before-schema-fix-" + TODAY + "\n");
            int id = 1;
            for (SchemaMismatch m : validRecords) {
                if (TABLE_MISSING.equals(m.getColumn()) && metadata != null) {
                    fw.write(generateCreateTableChangeset(id++, m.getTable(), metadata, MYSQL_DIALECT));
                } else if (MISSING.equals(m.getFound()) && !TABLE_MISSING.equals(m.getColumn()) && metadata != null) {
                    fw.write(generateAddColumnChangeset(id++, m, metadata, MYSQL_DIALECT));
                } else if (!TABLE_MISSING.equals(m.getColumn())) {
                    fw.write(generateYamlChangeset(id++, m, dbDialect));
                }
            }
            System.out.println("MySQL changeset written to: " + changesetFile);
        } catch (Exception e) {
            throw new RuntimeException("Error writing MySQL changeset: " + e.getMessage(), e);
        }
    }

    public static void writeChangesetForOracle(List<SchemaMismatch> list, String dbDialect, String changesetFile) {
        writeChangesetForOracle(list, dbDialect, changesetFile, null);
    }

    public static void writeChangesetForOracle(List<SchemaMismatch> list, String dbDialect, String changesetFile, Metadata metadata) {
        if (list == null || list.isEmpty()) { System.out.println("No Oracle changes to write."); return; }
        try (FileWriter fw = new FileWriter(changesetFile)) {
            fw.write("databaseChangeLog:\n");
            fw.write("  - changeSet:\n");
            fw.write("      id: tag-before-oracle-schema-fix-" + TODAY + "\n");
            fw.write("      author: " + AUTHOR + "\n");
            fw.write("      changes:\n");
            fw.write("        - tagDatabase:\n");
            fw.write("            tag: before-oracle-schema-fix-" + TODAY + "\n");
            int id = 1;
            for (SchemaMismatch m : list) {
                String changesetId = CHANGESET_ID_PREFIX + String.format(CHANGESET_ID_FORMAT, id++);
                if (TABLE_MISSING.equals(m.getColumn()) && metadata != null) {
                    fw.write(generateCreateTableChangeset(id - 1, m.getTable(), metadata, ORACLE_DIALECT));
                } else if (MISSING.equals(m.getFound()) && !TABLE_MISSING.equals(m.getColumn()) && metadata != null) {
                    fw.write(generateAddColumnChangeset(id - 1, m, metadata, ORACLE_DIALECT));
                } else if (SEQUENCE_TABLE.equalsIgnoreCase(m.getTable()) && MISSING.equalsIgnoreCase(m.getFound())) {
                    fw.write(generateOracleSequenceChangeset(changesetId, m));
                } else if (!TABLE_MISSING.equals(m.getColumn())) {
                    fw.write(generateOracleColumnChangeset(changesetId, m));
                }
            }
            System.out.println("Oracle changeset written to: " + changesetFile);
        } catch (Exception e) {
            throw new RuntimeException("Error writing Oracle changeset: " + e.getMessage(), e);
        }
    }

    private static String generateAddColumnChangeset(int id, SchemaMismatch m, Metadata metadata, String dbDialect) {
        Table table = findTable(metadata, m.getTable());
        if (table == null) return "";

        Column column = findColumn(table, m.getColumn());
        if (column == null) return "";

        String changesetId = CHANGESET_ID_PREFIX + String.format(CHANGESET_ID_FORMAT, id);
        String colType = normalizeDataType(column.getSqlType(metadata), dbDialect);
        boolean nullable = column.isNullable();

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(changesetId).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      runOnChange: false\n");
        sb.append("      comment: Add missing column ").append(m.getColumn()).append(" to ").append(m.getTable()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("          and:\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(m.getTable()).append("\n");
        sb.append("            - not:\n");
        sb.append("                columnExists:\n");
        sb.append("                  tableName: ").append(m.getTable()).append("\n");
        sb.append("                  columnName: ").append(m.getColumn()).append("\n");
        sb.append("      changes:\n");
        sb.append("        - addColumn:\n");
        sb.append("            tableName: ").append(m.getTable()).append("\n");
        sb.append("            columns:\n");
        sb.append("              - column:\n");
        sb.append("                  name: ").append(m.getColumn()).append("\n");
        sb.append("                  type: ").append(colType).append("\n");
        if (!nullable) {
            sb.append("                  constraints:\n");
            sb.append("                    nullable: false\n");
        }
        sb.append("      rollback:\n");
        sb.append("        - dropColumn:\n");
        sb.append("            tableName: ").append(m.getTable()).append("\n");
        sb.append("            columnName: ").append(m.getColumn()).append("\n");
        return sb.toString();
    }

    private static Column findColumn(Table table, String columnName) {
        for (Column col : table.getColumns()) {
            if (col.getName().equalsIgnoreCase(columnName)) {
                return col;
            }
        }
        return null;
    }

    private static String generateCreateTableChangeset(int id, String tableName, Metadata metadata, String dbDialect) {
        Table table = findTable(metadata, tableName);
        if (table == null) return "";

        String changesetId = CHANGESET_ID_PREFIX + String.format(CHANGESET_ID_FORMAT, id);
        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(changesetId).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      runOnChange: false\n");
        sb.append("      comment: Create missing table ").append(tableName).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("          not:\n");
        sb.append("            tableExists:\n");
        sb.append("              tableName: ").append(tableName).append("\n");
        sb.append("      changes:\n");
        sb.append("        - createTable:\n");
        sb.append("            tableName: ").append(tableName).append("\n");
        sb.append("            columns:\n");

        PrimaryKey pk = table.getPrimaryKey();
        List<String> pkColumns = new java.util.ArrayList<>();
        if (pk != null) {
            for (Column pkCol : pk.getColumns()) {
                pkColumns.add(pkCol.getName());
            }
        }

        for (Column column : table.getColumns()) {
            String colName = column.getName();
            String sqlType = column.getSqlType(metadata);
            String colType = normalizeDataType(sqlType, dbDialect);
            boolean nullable = column.isNullable();
            boolean isPk = pkColumns.contains(colName);

            sb.append("              - column:\n");
            sb.append("                  name: ").append(colName).append("\n");
            sb.append("                  type: ").append(colType).append("\n");

            if (isPk || !nullable) {
                sb.append("                  constraints:\n");
                if (isPk) {
                    sb.append("                    primaryKey: true\n");
                    sb.append("                    nullable: false\n");
                } else {
                    sb.append("                    nullable: false\n");
                }
            }
        }

        sb.append("      rollback:\n");
        sb.append("        - dropTable:\n");
        sb.append("            tableName: ").append(tableName).append("\n");
        return sb.toString();
    }

    private static Table findTable(Metadata metadata, String tableName) {
        for (var namespace : metadata.getDatabase().getNamespaces()) {
            for (Table t : namespace.getTables()) {
                if (t.getName().equalsIgnoreCase(tableName)) {
                    return t;
                }
            }
        }
        return null;
    }

    private static String generateYamlChangeset(int id, SchemaMismatch m, String dbDialect) {
        StringBuilder sb = new StringBuilder();
        String table = m.getTable();
        String column = getColumnName(m.getColumn());
        String normalizedType = normalizeDataType(m.getExpected(), dbDialect);
        String changesetId = CHANGESET_ID_PREFIX + String.format(CHANGESET_ID_FORMAT, id);
        sb.append("  - changeSet:\n").append("      id: ").append(changesetId).append("\n")
                .append("      author: ").append(AUTHOR).append("\n")
                .append("      runOnChange: false\n")
                .append("      comment: Modify ").append(column).append(" column to ").append(normalizedType).append(" in ").append(table).append(" table\n")
                .append("      preConditions:\n").append("        - onFail: MARK_RAN\n")
                .append("          tableExists:\n").append("            tableName: ").append(table).append("\n")
                .append("      changes:\n")
                .append("        - modifyDataType:\n").append("            tableName: ").append(table).append("\n")
                .append("            columnName: ").append(column).append("\n")
                .append("            newDataType: ").append(normalizedType).append("\n")
                .append("      rollback:\n").append("        - modifyDataType:\n")
                .append("            tableName: ").append(table).append("\n")
                .append("            columnName: ").append(column).append("\n")
                .append("            newDataType: ").append(normalizeDataType(m.getFound(), dbDialect)).append("\n");
        return sb.toString();
    }

    private static String generateOracleSequenceChangeset(String changesetId, SchemaMismatch m) {
        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n").append("      id: ").append(changesetId).append("\n")
                .append("      author: ").append(AUTHOR).append("\n")
                .append("      comment: Create missing sequence ").append(m.getColumn()).append("\n")
                .append("      changes:\n").append("        - createSequence:\n")
                .append("            sequenceName: ").append(m.getColumn()).append("\n")
                .append("            startValue: 1\n").append("            incrementBy: 50\n")
                .append("      rollback:\n").append("        - dropSequence:\n")
                .append("            sequenceName: ").append(m.getColumn()).append("\n");
        return sb.toString();
    }

    private static String generateOracleColumnChangeset(String changesetId, SchemaMismatch m) {
        StringBuilder sb = new StringBuilder();
        String table = m.getTable();
        String column = m.getColumn();
        String found = m.getFound().toLowerCase();
        String expected = m.getExpected().toLowerCase();
        String newType = normalizeDataType(m.getExpected(), ORACLE_DIALECT);
        String oldType = normalizeDataType(m.getFound(), ORACLE_DIALECT);

        sb.append("  - changeSet:\n").append("      id: ").append(changesetId).append("\n")
                .append("      author: ").append(AUTHOR).append("\n")
                .append("      comment: Modify ").append(column).append(" from ").append(found).append(" to ").append(expected).append(" in ").append(table).append("\n")
                .append("      preConditions:\n").append("        - onFail: MARK_RAN\n")
                .append("          tableExists:\n").append("            tableName: ").append(table).append("\n")
                .append("      changes:\n");

        if ((found.contains("clob") && expected.contains("varchar")) || (found.contains("varchar") && expected.contains("clob"))) {
            String tmpCol = column + "_TMP";
            boolean isShrinking = found.contains("clob") && expected.contains("varchar");
            String size = extractSize(expected);
            String valueComputed = isShrinking ? "SUBSTR(" + column + ", 1, " + (size.isEmpty() ? "255" : size) + ")" : column;
            sb.append("        - addColumn:\n").append("            tableName: ").append(table).append("\n")
                    .append("            columns:\n").append("              - column:\n")
                    .append("                  name: ").append(tmpCol).append("\n")
                    .append("                  type: ").append(newType).append("\n")
                    .append("        - update:\n").append("            tableName: ").append(table).append("\n")
                    .append("            columns:\n").append("              - column:\n")
                    .append("                  name: ").append(tmpCol).append("\n")
                    .append("                  valueComputed: ").append(valueComputed).append("\n")
                    .append("        - dropColumn:\n").append("            tableName: ").append(table).append("\n")
                    .append("            columnName: ").append(column).append("\n")
                    .append("        - renameColumn:\n").append("            tableName: ").append(table).append("\n")
                    .append("            oldColumnName: ").append(tmpCol).append("\n")
                    .append("            newColumnName: ").append(column).append("\n");
        } else {
            String tmpCol = column + "_TMP";
            sb.append("        - addColumn:\n").append("            tableName: ").append(table).append("\n")
                    .append("            columns:\n").append("              - column:\n")
                    .append("                  name: ").append(tmpCol).append("\n")
                    .append("                  type: ").append(newType).append("\n")
                    .append("        - update:\n").append("            tableName: ").append(table).append("\n")
                    .append("            columns:\n").append("              - column:\n")
                    .append("                  name: ").append(tmpCol).append("\n")
                    .append("                  valueComputed: ").append(column).append("\n")
                    .append("        - dropColumn:\n").append("            tableName: ").append(table).append("\n")
                    .append("            columnName: ").append(column).append("\n")
                    .append("        - renameColumn:\n").append("            tableName: ").append(table).append("\n")
                    .append("            oldColumnName: ").append(tmpCol).append("\n")
                    .append("            newColumnName: ").append(column).append("\n");
        }
        sb.append("      rollback:\n").append("        - modifyDataType:\n")
                .append("            tableName: ").append(table).append("\n")
                .append("            columnName: ").append(column).append("\n")
                .append("            newDataType: ").append(oldType).append("\n");
        return sb.toString();
    }

    private static String normalizeDataType(String dataType, String dbDialect) {
        if (dataType == null) return dbDialect.equals(ORACLE_DIALECT) ? "VARCHAR2(255)" : "VARCHAR(255)";
        String type = dataType.toLowerCase().trim();
        if (type.startsWith("enum")) return dbDialect.equals(ORACLE_DIALECT) ? "VARCHAR2(255)" : dataType.toUpperCase();
        String size = extractSize(type);
        return dbDialect.equals(ORACLE_DIALECT) ? normalizeForOracle(type, size).toUpperCase() : normalizeForMySQL(type, size);
    }

    private static String normalizeForMySQL(String type, String size) {
        if (type.contains("varchar") || type.contains("character varying")) return size.isEmpty() ? "VARCHAR(255)" : "VARCHAR(" + size + ")";
        if (type.contains("char") && !type.contains("varchar")) return size.isEmpty() ? "CHAR(1)" : "CHAR(" + size + ")";
        if (type.contains("bigint")) return "BIGINT";
        if (type.contains("smallint")) return "SMALLINT";
        if (type.contains("tinyint")) return "TINYINT";
        if (type.contains("int")) return "INT";
        if (type.contains("decimal") || type.contains("numeric")) return type.contains("(") ? type.toUpperCase() : type.toUpperCase() + "(10,2)";
        if (type.contains("float")) return "FLOAT";
        if (type.contains("double")) return "DOUBLE";
        if (type.contains("datetime")) return "DATETIME";
        if (type.contains("timestamp")) return "TIMESTAMP";
        if (type.contains("date")) return "DATE";
        if (type.contains("time")) return "TIME";
        if (type.contains("longtext")) return "LONGTEXT";
        if (type.contains("text")) return "TEXT";
        if (type.contains("blob") || type.contains("binary")) return "BLOB";
        if (type.contains("boolean") || type.contains("bit")) return "BOOLEAN";
        return type.toUpperCase();
    }

    private static String normalizeForOracle(String type, String size) {
        if (type.contains("varchar") || type.contains("character varying")) return size.isEmpty() ? "VARCHAR2(255)" : "VARCHAR2(" + size + ")";
        if (type.contains("char") && !type.contains("varchar")) return size.isEmpty() ? "CHAR(1)" : "CHAR(" + size + ")";
        if (type.contains("bigint")) return "NUMBER(19,0)";
        if (type.contains("smallint")) return "NUMBER(5,0)";
        if (type.contains("tinyint")) return "NUMBER(3,0)";
        if (type.contains("int")) return "NUMBER(10,0)";
        if (type.contains("decimal") || type.contains("numeric")) return type.contains("(") ? type : "NUMBER(10,2)";
        if (type.contains("float")) return "FLOAT";
        if (type.contains("double")) return "DOUBLE PRECISION";
        if (type.contains("datetime") || type.contains("timestamp")) return "TIMESTAMP";
        if (type.contains("date") || type.contains("time")) return "DATE";
        if (type.contains("text") || type.contains("longtext")) return "CLOB";
        if (type.contains("blob") || type.contains("binary")) return "BLOB";
        if (type.contains("boolean") || type.contains("bit")) return "NUMBER(1,0)";
        return type;
    }

    private static String getColumnName(String col) {
        if (col.endsWith("_LENGTH")) return col.substring(0, col.length() - 7);
        if (col.endsWith("_PRECISION")) return col.substring(0, col.length() - 10);
        if (col.endsWith("_SCALE")) return col.substring(0, col.length() - 6);
        if (col.endsWith("_NULLABLE")) return col.substring(0, col.length() - 9);
        return col;
    }

    private static String extractSize(String type) {
        int start = type.indexOf('('), end = type.indexOf(')');
        return (start != -1 && end != -1 && start < end) ? type.substring(start + 1, end) : "";
    }
}
