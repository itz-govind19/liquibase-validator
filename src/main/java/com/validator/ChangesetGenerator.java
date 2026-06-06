package com.validator;

import org.hibernate.boot.Metadata;
import org.hibernate.mapping.*;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.ForeignKey;
import org.hibernate.mapping.Index;
import org.hibernate.mapping.Table;
import org.hibernate.mapping.UniqueKey;

import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class ChangesetGenerator {

    private static final String AUTHOR = "auto-generated";
    private static final String ID_PREFIX = "GS" + new SimpleDateFormat("ddMMyyyy").format(new Date()) + "-";

    public static void generate(List<SchemaMismatch> mismatches, Metadata metadata, String dbType, String outputFile) {
        try {
            List<String> changesets = new ArrayList<>();
            int id = 1;

            // 1. Sequences
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.SEQUENCE_MISSING) {
                    changesets.add(writeCreateSequence(id++, m));
                }
            }

            // 2. Missing tables
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.TABLE_MISSING) {
                    String cs = writeCreateTable(id++, m.getTable(), metadata);
                    if (cs != null) changesets.add(cs);
                }
            }

            // 3. Missing columns
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.COLUMN_MISSING) {
                    String cs = writeAddColumn(id++, m, metadata);
                    if (cs != null) changesets.add(cs);
                }
            }

            // 4. Type / length / precision / scale mismatches
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.TYPE_MISMATCH
                        || m.getMismatchType() == MismatchType.LENGTH_MISMATCH
                        || m.getMismatchType() == MismatchType.PRECISION_MISMATCH
                        || m.getMismatchType() == MismatchType.SCALE_MISMATCH) {
                    changesets.add(writeModifyDataType(id++, m));
                }
            }

            // 5. Nullable mismatches
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.NULLABLE_MISMATCH) {
                    changesets.add(writeNullableChange(id++, m, metadata));
                }
            }

            // 6. Missing foreign keys
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.FOREIGN_KEY_MISSING && metadata != null) {
                    Table table = findTable(metadata, m.getTable());
                    if (table == null) continue;
                    ForeignKey fk = findForeignKey(table, m.getColumn());
                    if (fk != null) {
                        String cs = writeAddForeignKey(id++, fk, table);
                        if (cs != null) changesets.add(cs);
                    }
                }
            }

            // 7. Missing unique constraints
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.UNIQUE_MISSING && metadata != null) {
                    Table table = findTable(metadata, m.getTable());
                    if (table == null) continue;
                    UniqueKey uk = findUniqueKey(table, m.getColumn());
                    if (uk != null) {
                        String cs = writeAddUniqueConstraint(id++, uk, table);
                        if (cs != null) changesets.add(cs);
                    }
                }
            }

            // 8. Missing indexes
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.INDEX_MISSING && metadata != null) {
                    Table table = findTable(metadata, m.getTable());
                    if (table == null) continue;
                    Index idx = findIndex(table, m.getColumn());
                    if (idx != null) {
                        String cs = writeCreateIndex(id++, idx, table);
                        if (cs != null) changesets.add(cs);
                    }
                }
            }

            // 9. Missing primary keys
            for (SchemaMismatch m : mismatches) {
                if (m.getMismatchType() == MismatchType.PRIMARY_KEY_MISSING && metadata != null) {
                    Table table = findTable(metadata, m.getTable());
                    if (table != null && table.getPrimaryKey() != null) {
                        String cs = writeAddPrimaryKey(id++, table);
                        if (cs != null) changesets.add(cs);
                    }
                }
            }

            // Write YAML file
            try (FileWriter fw = new FileWriter(outputFile)) {
                fw.write("databaseChangeLog:\n");
                for (String cs : changesets) {
                    fw.write(cs);
                }
            }
            System.out.println("Changeset written to: " + outputFile + " (" + changesets.size() + " changesets)");

        } catch (Exception e) {
            System.err.println("Error generating changeset: " + e.getMessage());
            e.printStackTrace();
        }
    }

    // ==================== YAML WRITERS ====================

    private static String csId(int id) {
        return ID_PREFIX + String.format("%04d", id);
    }

    private static String writeCreateSequence(int id, SchemaMismatch m) {
        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Create missing sequence ").append(m.getColumn()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - not:\n");
        sb.append("            sequenceExists:\n");
        sb.append("              sequenceName: ").append(m.getColumn()).append("\n");
        sb.append("      changes:\n");
        sb.append("        - createSequence:\n");
        sb.append("            sequenceName: ").append(m.getColumn()).append("\n");
        sb.append("            startValue: 1\n");
        sb.append("            incrementBy: 50\n");
        return sb.toString();
    }

    private static String writeCreateTable(int id, String tableName, Metadata metadata) {
        Table table = findTable(metadata, tableName);
        if (table == null) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Create missing table ").append(tableName).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - not:\n");
        sb.append("            tableExists:\n");
        sb.append("              tableName: ").append(tableName).append("\n");
        sb.append("      changes:\n");
        sb.append("        - createTable:\n");
        sb.append("            tableName: ").append(tableName).append("\n");
        sb.append("            columns:\n");

        Set<String> pkCols = getPkColumnNames(table);
        for (Column column : table.getColumns()) {
            sb.append("              - column:\n");
            sb.append("                  name: ").append(column.getName()).append("\n");
            sb.append("                  type: ").append(column.getSqlType(metadata)).append("\n");
            if (pkCols.contains(column.getName())) {
                sb.append("                  constraints:\n");
                sb.append("                    primaryKey: true\n");
                sb.append("                    nullable: false\n");
            } else if (!column.isNullable()) {
                sb.append("                  constraints:\n");
                sb.append("                    nullable: false\n");
            }
        }
        return sb.toString();
    }

    private static String writeAddColumn(int id, SchemaMismatch m, Metadata metadata) {
        Table table = findTable(metadata, m.getTable());
        if (table == null) return null;
        Column column = findColumn(table, m.getColumn());
        if (column == null) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Add missing column ").append(m.getColumn()).append(" to ").append(m.getTable()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - and:\n");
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
        sb.append("                  type: ").append(column.getSqlType(metadata)).append("\n");
        if (!column.isNullable()) {
            sb.append("                  constraints:\n");
            sb.append("                    nullable: false\n");
        }
        return sb.toString();
    }

    private static String writeModifyDataType(int id, SchemaMismatch m) {
        String pureType = extractPureType(m.getExpected());
        String defaultValue = extractDefaultValue(m.getExpected());

        if (isIncompatibleOracleChange(m.getFound(), pureType)) {
            return writeOracleTempColumnMigration(id, m, pureType, defaultValue);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Modify ").append(m.getColumn()).append(" from ").append(m.getFound()).append(" to ").append(pureType).append(" in ").append(m.getTable()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - and:\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(m.getTable()).append("\n");
        sb.append("            - columnExists:\n");
        sb.append("                tableName: ").append(m.getTable()).append("\n");
        sb.append("                columnName: ").append(m.getColumn()).append("\n");
        sb.append("      changes:\n");
        sb.append("        - modifyDataType:\n");
        sb.append("            tableName: ").append(m.getTable()).append("\n");
        sb.append("            columnName: ").append(m.getColumn()).append("\n");
        sb.append("            newDataType: ").append(pureType).append("\n");
        if (defaultValue != null) {
            sb.append("        - addDefaultValue:\n");
            sb.append("            tableName: ").append(m.getTable()).append("\n");
            sb.append("            columnName: ").append(m.getColumn()).append("\n");
            sb.append("            defaultValueComputed: ").append(defaultValue).append("\n");
        }
        return sb.toString();
    }

    private static String writeOracleTempColumnMigration(int id, SchemaMismatch m, String newType, String defaultValue) {
        String table = m.getTable();
        String column = m.getColumn();
        String tmpCol = column + "_TMP";
        String valueComputed = buildConversionExpression(column, m.getFound(), newType);

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Migrate ").append(column).append(" from ").append(m.getFound()).append(" to ").append(newType).append(" in ").append(table).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - and:\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(table).append("\n");
        sb.append("            - columnExists:\n");
        sb.append("                tableName: ").append(table).append("\n");
        sb.append("                columnName: ").append(column).append("\n");
        sb.append("      changes:\n");
        sb.append("        - addColumn:\n");
        sb.append("            tableName: ").append(table).append("\n");
        sb.append("            columns:\n");
        sb.append("              - column:\n");
        sb.append("                  name: ").append(tmpCol).append("\n");
        sb.append("                  type: ").append(newType).append("\n");
        sb.append("        - sql:\n");
        sb.append("            sql: UPDATE ").append(table).append(" SET ").append(tmpCol).append(" = ").append(valueComputed).append("\n");
        sb.append("        - dropColumn:\n");
        sb.append("            tableName: ").append(table).append("\n");
        sb.append("            columnName: ").append(column).append("\n");
        sb.append("        - renameColumn:\n");
        sb.append("            tableName: ").append(table).append("\n");
        sb.append("            oldColumnName: ").append(tmpCol).append("\n");
        sb.append("            newColumnName: ").append(column).append("\n");
        sb.append("            columnDataType: ").append(newType).append("\n");
        if (defaultValue != null) {
            sb.append("        - addDefaultValue:\n");
            sb.append("            tableName: ").append(table).append("\n");
            sb.append("            columnName: ").append(column).append("\n");
            sb.append("            defaultValueComputed: ").append(defaultValue).append("\n");
        }
        return sb.toString();
    }

    private static String writeNullableChange(int id, SchemaMismatch m, Metadata metadata) {
        String colType = "VARCHAR(255)";
        String defaultVal = "''";
        if (metadata != null) {
            Table table = findTable(metadata, m.getTable());
            if (table != null) {
                Column col = findColumn(table, m.getColumn());
                if (col != null) {
                    colType = col.getSqlType(metadata);
                    defaultVal = getDefaultForType(colType);
                }
            }
        }

        String action = "false".equals(m.getExpected()) ? "Add NOT NULL" : "Drop NOT NULL";

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: ").append(action).append(" on ").append(m.getColumn()).append(" in ").append(m.getTable()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - and:\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(m.getTable()).append("\n");
        sb.append("            - columnExists:\n");
        sb.append("                tableName: ").append(m.getTable()).append("\n");
        sb.append("                columnName: ").append(m.getColumn()).append("\n");
        sb.append("      changes:\n");

        if ("false".equals(m.getExpected())) {
            sb.append("        - addNotNullConstraint:\n");
            sb.append("            tableName: ").append(m.getTable()).append("\n");
            sb.append("            columnName: ").append(m.getColumn()).append("\n");
            sb.append("            columnDataType: ").append(colType).append("\n");
            sb.append("            defaultNullValue: ").append(defaultVal).append("\n");
        } else {
            sb.append("        - dropNotNullConstraint:\n");
            sb.append("            tableName: ").append(m.getTable()).append("\n");
            sb.append("            columnName: ").append(m.getColumn()).append("\n");
            sb.append("            columnDataType: ").append(colType).append("\n");
        }
        return sb.toString();
    }

    private static String writeAddPrimaryKey(int id, Table table) {
        org.hibernate.mapping.PrimaryKey pk = table.getPrimaryKey();
        if (pk == null) return null;
        List<String> pkCols = new ArrayList<>();
        for (Column col : pk.getColumns()) pkCols.add(col.getName());
        if (pkCols.isEmpty()) return null;
        String pkName = pk.getName() != null ? pk.getName() : "PK_" + table.getName().toUpperCase();

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Add PK on ").append(table.getName()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - and:\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(table.getName()).append("\n");
        sb.append("            - not:\n");
        sb.append("                primaryKeyExists:\n");
        sb.append("                  tableName: ").append(table.getName()).append("\n");
        sb.append("      changes:\n");
        sb.append("        - addPrimaryKey:\n");
        sb.append("            tableName: ").append(table.getName()).append("\n");
        sb.append("            columnNames: ").append(String.join(",", pkCols)).append("\n");
        sb.append("            constraintName: ").append(pkName).append("\n");
        return sb.toString();
    }

    private static String writeAddForeignKey(int id, ForeignKey fk, Table table) {
        String fkName = fk.getName();
        if (fkName == null) return null;
        Table refTable = fk.getReferencedTable();
        if (refTable == null) return null;

        List<String> fkCols = new ArrayList<>();
        for (Column col : fk.getColumns()) fkCols.add(col.getName());
        List<String> refCols = new ArrayList<>();
        if (fk.getReferencedColumns() != null && !fk.getReferencedColumns().isEmpty()) {
            for (Column col : fk.getReferencedColumns()) refCols.add(col.getName());
        } else if (refTable.getPrimaryKey() != null) {
            for (Column col : refTable.getPrimaryKey().getColumns()) refCols.add(col.getName());
        }
        if (fkCols.isEmpty() || refCols.isEmpty()) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Add FK ").append(fkName).append(" on ").append(table.getName()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - and:\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(table.getName()).append("\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(refTable.getName()).append("\n");
        sb.append("            - primaryKeyExists:\n");
        sb.append("                tableName: ").append(refTable.getName()).append("\n");
        sb.append("            - not:\n");
        sb.append("                foreignKeyConstraintExists:\n");
        sb.append("                  foreignKeyName: ").append(fkName).append("\n");
        sb.append("                  foreignKeyTableName: ").append(table.getName()).append("\n");
        sb.append("      changes:\n");
        sb.append("        - addForeignKeyConstraint:\n");
        sb.append("            constraintName: ").append(fkName).append("\n");
        sb.append("            baseTableName: ").append(table.getName()).append("\n");
        sb.append("            baseColumnNames: ").append(String.join(",", fkCols)).append("\n");
        sb.append("            referencedTableName: ").append(refTable.getName()).append("\n");
        sb.append("            referencedColumnNames: ").append(String.join(",", refCols)).append("\n");
        return sb.toString();
    }

    private static String writeAddUniqueConstraint(int id, UniqueKey uk, Table table) {
        String ukName = uk.getName();
        if (ukName == null) return null;
        List<String> cols = new ArrayList<>();
        for (Column col : uk.getColumns()) cols.add(col.getName());
        if (cols.isEmpty()) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Add unique ").append(ukName).append(" on ").append(table.getName()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - tableExists:\n");
        sb.append("            tableName: ").append(table.getName()).append("\n");
        sb.append("      changes:\n");
        sb.append("        - addUniqueConstraint:\n");
        sb.append("            tableName: ").append(table.getName()).append("\n");
        sb.append("            columnNames: ").append(String.join(",", cols)).append("\n");
        sb.append("            constraintName: ").append(ukName).append("\n");
        return sb.toString();
    }

    private static String writeCreateIndex(int id, Index index, Table table) {
        String indexName = index.getName();
        if (indexName == null) return null;
        List<String> cols = new ArrayList<>();
        for (Column col : index.getColumns()) cols.add(col.getName());
        if (cols.isEmpty()) return null;

        StringBuilder sb = new StringBuilder();
        sb.append("  - changeSet:\n");
        sb.append("      id: ").append(csId(id)).append("\n");
        sb.append("      author: ").append(AUTHOR).append("\n");
        sb.append("      comment: Create index ").append(indexName).append(" on ").append(table.getName()).append("\n");
        sb.append("      preConditions:\n");
        sb.append("        - onFail: MARK_RAN\n");
        sb.append("        - and:\n");
        sb.append("            - tableExists:\n");
        sb.append("                tableName: ").append(table.getName()).append("\n");
        sb.append("            - not:\n");
        sb.append("                indexExists:\n");
        sb.append("                  indexName: ").append(indexName).append("\n");
        sb.append("                  tableName: ").append(table.getName()).append("\n");
        sb.append("      changes:\n");
        sb.append("        - createIndex:\n");
        sb.append("            tableName: ").append(table.getName()).append("\n");
        sb.append("            indexName: ").append(indexName).append("\n");
        sb.append("            columns:\n");
        for (String colName : cols) {
            sb.append("              - column:\n");
            sb.append("                  name: ").append(colName).append("\n");
        }
        return sb.toString();
    }

    // ==================== TYPE HELPERS ====================

    private static String extractPureType(String typeExpr) {
        if (typeExpr == null) return "VARCHAR(255)";
        int idx = typeExpr.toLowerCase().indexOf(" default ");
        return idx > 0 ? typeExpr.substring(0, idx).trim() : typeExpr.trim();
    }

    private static String extractDefaultValue(String typeExpr) {
        if (typeExpr == null) return null;
        int idx = typeExpr.toLowerCase().indexOf(" default ");
        return idx > 0 ? typeExpr.substring(idx + 9).trim() : null;
    }

    private static boolean isIncompatibleOracleChange(String fromType, String toType) {
        if (fromType == null || toType == null) return false;
        String from = fromType.toLowerCase().replaceAll("\\(.*\\)", "").trim();
        String to = toType.toLowerCase().replaceAll("\\(.*\\)", "").trim();
        if (from.equals(to)) return false;
        if ((from.equals("clob") && isStr(to)) || (isStr(from) && to.equals("clob"))) return true;
        if (from.equals("blob") || to.equals("blob")) return true;
        if (from.equals("long") || to.equals("long")) return true;
        if (isNum(from) && isStr(to)) return true;
        if (isStr(from) && isNum(to)) return true;
        if (isTemporal(from) && isStr(to)) return true;
        if (isStr(from) && isTemporal(to)) return true;
        return false;
    }

    private static boolean isStr(String t) { return t.contains("varchar") || t.contains("char") || t.contains("text"); }
    private static boolean isNum(String t) { return t.equals("number") || t.equals("float") || t.contains("int") || t.equals("decimal") || t.equals("numeric") || t.equals("double"); }
    private static boolean isTemporal(String t) { return t.contains("timestamp") || t.equals("date"); }

    private static String buildConversionExpression(String column, String fromType, String toType) {
        String from = fromType.toLowerCase().replaceAll("\\(.*\\)", "").trim();
        String to = toType.toLowerCase().replaceAll("\\(.*\\)", "").trim();
        if (from.equals("clob") && isStr(to)) {
            String size = extractSize(toType);
            return "DBMS_LOB.SUBSTR(" + column + ", " + (size.isEmpty() ? "4000" : size) + ", 1)";
        }
        if (isStr(from) && to.equals("clob")) return "TO_CLOB(" + column + ")";
        if (isNum(from) && isStr(to)) return "TO_CHAR(" + column + ")";
        if (isStr(from) && isNum(to)) return "TO_NUMBER(" + column + ")";
        if (isTemporal(from) && isStr(to)) return "TO_CHAR(" + column + ", 'YYYY-MM-DD HH24:MI:SS')";
        if (isStr(from) && isTemporal(to)) return "TO_TIMESTAMP(" + column + ", 'YYYY-MM-DD HH24:MI:SS')";
        return column;
    }

    private static String extractSize(String type) {
        int s = type.indexOf('('), e = type.indexOf(')');
        return (s > 0 && e > s) ? type.substring(s + 1, e).split(",")[0].trim() : "";
    }

    private static String getDefaultForType(String sqlType) {
        if (sqlType == null) return "''";
        String t = sqlType.toLowerCase();
        if (t.contains("varchar") || t.contains("char") || t.contains("text") || t.contains("clob")) return "''";
        if (t.contains("int") || t.contains("number") || t.contains("numeric") || t.contains("decimal") || t.contains("float") || t.contains("double")) return "0";
        if (t.contains("timestamp") || t.contains("date")) return "1970-01-01 00:00:00";
        if (t.contains("boolean") || t.contains("bit")) return "0";
        return "''";
    }

    // ==================== METADATA LOOKUP ====================

    private static Table findTable(Metadata metadata, String tableName) {
        if (metadata == null) return null;
        for (var ns : metadata.getDatabase().getNamespaces())
            for (Table t : ns.getTables())
                if (t.getName().equalsIgnoreCase(tableName)) return t;
        return null;
    }

    private static Column findColumn(Table table, String columnName) {
        for (Column col : table.getColumns())
            if (col.getName().equalsIgnoreCase(columnName)) return col;
        return null;
    }

    private static ForeignKey findForeignKey(Table table, String fkName) {
        for (ForeignKey fk : table.getForeignKeys().values())
            if (fkName.equalsIgnoreCase(fk.getName())) return fk;
        return null;
    }

    private static UniqueKey findUniqueKey(Table table, String ukName) {
        for (UniqueKey uk : table.getUniqueKeys().values())
            if (ukName.equalsIgnoreCase(uk.getName())) return uk;
        return null;
    }

    private static Index findIndex(Table table, String indexName) {
        for (Index idx : table.getIndexes().values())
            if (indexName.equalsIgnoreCase(idx.getName())) return idx;
        return null;
    }

    private static Set<String> getPkColumnNames(Table table) {
        Set<String> pkCols = new HashSet<>();
        PrimaryKey pk = table.getPrimaryKey();
        if (pk != null) for (Column col : pk.getColumns()) pkCols.add(col.getName());
        return pkCols;
    }
}
