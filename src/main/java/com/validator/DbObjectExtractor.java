package com.validator;

import java.io.*;
import java.sql.*;
import java.util.*;

public class DbObjectExtractor {

    private static Properties config = new Properties();

    static {
        try {
            String externalConfig = System.getProperty("config.file");
            InputStream is;
            if (externalConfig != null) {
                is = new FileInputStream(externalConfig);
            } else {
                is = DbObjectExtractor.class.getClassLoader().getResourceAsStream("application.properties");
            }
            if (is == null) throw new RuntimeException("application.properties not found");
            config.load(is);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String get(String key) {
        String val = config.getProperty(key);
        if (val == null) throw new RuntimeException("Missing required property: " + key);
        return val.trim();
    }

    public static void main(String[] args) throws Exception {
        String dbType = get("db.type");
        Connection connection = getConnection(dbType);

        System.out.println("Extracting DB objects for: " + dbType.toUpperCase());

        List<DbObject> procedures = extractProcedures(connection, dbType);
        List<DbObject> functions = extractFunctions(connection, dbType);
        List<DbObject> triggers = extractTriggers(connection, dbType);

        writeYaml(procedures, "db.changelog-procedures-" + dbType + ".yml", "PROCEDURE", dbType);
        writeYaml(functions, "db.changelog-functions-" + dbType + ".yml", "FUNCTION", dbType);
        writeYaml(triggers, "db.changelog-triggers-" + dbType + ".yml", "TRIGGER", dbType);

        connection.close();

        System.out.println("Extracted: " + procedures.size() + " procedures, "
                + functions.size() + " functions, " + triggers.size() + " triggers");
    }

    private static Connection getConnection(String dbType) throws Exception {
        if (dbType.equalsIgnoreCase("mysql")) {
            Class.forName(get("mysql.driver"));
            return DriverManager.getConnection(get("mysql.url"), get("mysql.username"), get("mysql.password"));
        } else {
            Class.forName(get("oracle.driver"));
            return DriverManager.getConnection(get("oracle.url"), get("oracle.username"), get("oracle.password"));
        }
    }

    // ==================== EXTRACT PROCEDURES ====================

    private static List<DbObject> extractProcedures(Connection conn, String dbType) throws Exception {
        if (dbType.equalsIgnoreCase("mysql")) {
            return extractMysqlObjects(conn, "PROCEDURE");
        } else {
            return extractOracleObjects(conn, "PROCEDURE");
        }
    }

    // ==================== EXTRACT FUNCTIONS ====================

    private static List<DbObject> extractFunctions(Connection conn, String dbType) throws Exception {
        if (dbType.equalsIgnoreCase("mysql")) {
            return extractMysqlObjects(conn, "FUNCTION");
        } else {
            return extractOracleObjects(conn, "FUNCTION");
        }
    }

    // ==================== EXTRACT TRIGGERS ====================

    private static List<DbObject> extractTriggers(Connection conn, String dbType) throws Exception {
        if (dbType.equalsIgnoreCase("mysql")) {
            return extractMysqlTriggers(conn);
        } else {
            return extractOracleTriggers(conn);
        }
    }

    // ==================== ORACLE ====================

    private static List<DbObject> extractOracleObjects(Connection conn, String objectType) throws Exception {
        List<DbObject> objects = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT OBJECT_NAME FROM USER_OBJECTS WHERE OBJECT_TYPE = ? ORDER BY OBJECT_NAME")) {
            ps.setString(1, objectType);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("OBJECT_NAME");
                    String source = getOracleSource(conn, objectType, name);
                    if (source != null && !source.trim().isEmpty()) {
                        objects.add(new DbObject(name, objectType, source));
                    }
                }
            }
        }
        return objects;
    }

    private static String getOracleSource(Connection conn, String objectType, String objectName) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT TEXT FROM USER_SOURCE WHERE TYPE = ? AND NAME = ? ORDER BY LINE")) {
            ps.setString(1, objectType);
            ps.setString(2, objectName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    sb.append(rs.getString("TEXT"));
                }
            }
        }
        String source = sb.toString().trim();
        if (!source.isEmpty()) {
            source = "CREATE OR REPLACE " + objectType + " " + source;
        }
        return source;
    }

    private static List<DbObject> extractOracleTriggers(Connection conn) throws Exception {
        List<DbObject> triggers = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT TRIGGER_NAME, DESCRIPTION, TRIGGER_BODY FROM USER_TRIGGERS ORDER BY TRIGGER_NAME")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("TRIGGER_NAME");
                    String description = rs.getString("DESCRIPTION");
                    String body = rs.getString("TRIGGER_BODY");
                    String source = "CREATE OR REPLACE TRIGGER " + description + "\n" + body;
                    triggers.add(new DbObject(name, "TRIGGER", source.trim()));
                }
            }
        }
        return triggers;
    }

    // ==================== MYSQL ====================

    private static List<DbObject> extractMysqlObjects(Connection conn, String objectType) throws Exception {
        List<DbObject> objects = new ArrayList<>();
        String dbName = conn.getCatalog();
        String showSql = objectType.equals("PROCEDURE")
                ? "SHOW PROCEDURE STATUS WHERE Db = ?"
                : "SHOW FUNCTION STATUS WHERE Db = ?";

        try (PreparedStatement ps = conn.prepareStatement(showSql)) {
            ps.setString(1, dbName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("Name");
                    String source = getMysqlObjectSource(conn, objectType, name);
                    if (source != null && !source.trim().isEmpty()) {
                        objects.add(new DbObject(name, objectType, source));
                    }
                }
            }
        }
        return objects;
    }

    private static String getMysqlObjectSource(Connection conn, String objectType, String name) throws Exception {
        String showSql = objectType.equals("PROCEDURE")
                ? "SHOW CREATE PROCEDURE " + name
                : "SHOW CREATE FUNCTION " + name;
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(showSql)) {
            if (rs.next()) {
                // Column name is "Create Procedure" or "Create Function"
                String colName = objectType.equals("PROCEDURE") ? "Create Procedure" : "Create Function";
                return rs.getString(colName);
            }
        }
        return null;
    }

    private static List<DbObject> extractMysqlTriggers(Connection conn) throws Exception {
        List<DbObject> triggers = new ArrayList<>();
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery("SHOW TRIGGERS")) {
            while (rs.next()) {
                String name = rs.getString("Trigger");
                String source = getMysqlTriggerSource(conn, name);
                if (source != null && !source.trim().isEmpty()) {
                    triggers.add(new DbObject(name, "TRIGGER", source));
                }
            }
        }
        return triggers;
    }

    private static String getMysqlTriggerSource(Connection conn, String name) throws Exception {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SHOW CREATE TRIGGER " + name)) {
            if (rs.next()) {
                return rs.getString("SQL Original Statement");
            }
        }
        return null;
    }

    // ==================== YAML WRITER ====================

    private static void writeYaml(List<DbObject> objects, String outputFile, String objectType, String dbType) throws Exception {
        try (FileWriter fw = new FileWriter(outputFile)) {
            fw.write("databaseChangeLog:\n");
            int id = 1;
            for (DbObject obj : objects) {
                String csId = "DBOBJ-" + String.format("%04d", id++);
                fw.write("  - changeSet:\n");
                fw.write("      id: " + csId + "\n");
                fw.write("      author: db-extractor\n");
                fw.write("      comment: " + objectType + " " + obj.name + "\n");
                fw.write("      runOnChange: true\n");
                fw.write("      preConditions:\n");
                fw.write("        - onFail: MARK_RAN\n");
                fw.write("        - sqlCheck:\n");
                fw.write("            expectedResult: 0\n");
                fw.write("            sql: " + buildExistenceCheck(obj.name, objectType, dbType) + "\n");
                fw.write("      changes:\n");
                fw.write("        - sql:\n");
                fw.write("            dbms: " + dbType + "\n");
                fw.write("            splitStatements: false\n");
                fw.write("            stripComments: false\n");
                fw.write("            sql: |-\n");
                for (String line : obj.source.split("\\r?\\n")) {
                    fw.write("              " + line + "\n");
                }
            }
        }
        System.out.println(objectType + " changelog written to: " + outputFile + " (" + objects.size() + " objects)");
    }

    private static String buildExistenceCheck(String objectName, String objectType, String dbType) {
        if (dbType.equalsIgnoreCase("mysql")) {
            if (objectType.equals("TRIGGER")) {
                return "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TRIGGERS WHERE TRIGGER_SCHEMA = DATABASE() AND TRIGGER_NAME = '" + objectName + "'";
            } else {
                return "SELECT COUNT(*) FROM INFORMATION_SCHEMA.ROUTINES WHERE ROUTINE_SCHEMA = DATABASE() AND ROUTINE_NAME = '" + objectName + "' AND ROUTINE_TYPE = '" + objectType + "'";
            }
        } else {
            if (objectType.equals("TRIGGER")) {
                return "SELECT COUNT(*) FROM USER_TRIGGERS WHERE TRIGGER_NAME = '" + objectName + "'";
            } else {
                return "SELECT COUNT(*) FROM USER_OBJECTS WHERE OBJECT_NAME = '" + objectName + "' AND OBJECT_TYPE = '" + objectType + "'";
            }
        }
    }

    // ==================== MODEL ====================

    private static class DbObject {
        final String name;
        final String type;
        final String source;

        DbObject(String name, String type, String source) {
            this.name = name;
            this.type = type;
            this.source = source;
        }
    }
}
