package com.validator;

import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.DirectoryResourceAccessor;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Properties;

public class LiquibaseApply {

    private static Properties config = new Properties();

    static {
        try {
            InputStream is = null;
            String externalConfig = System.getProperty("config.file");
            if (externalConfig != null && new File(externalConfig).exists()) {
                is = new FileInputStream(externalConfig);
            }
            if (is == null) {
                File localFile = new File("application.properties");
                if (localFile.exists()) {
                    is = new FileInputStream(localFile);
                }
            }
            if (is == null) {
                is = LiquibaseApply.class.getClassLoader().getResourceAsStream("application.properties");
            }
            if (is == null) throw new RuntimeException("application.properties not found");
            config.load(is);
            is.close();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String get(String key) {
        String val = config.getProperty(key);
        if (val == null) throw new RuntimeException("Missing required property: " + key);
        return val.trim();
    }

    public static void main(String[] args) {
        String dbType = get("db.type");
        String changesetFile;

        // Allow passing changeset file as argument
        if (args.length > 0) {
            changesetFile = args[0];
        } else {
            changesetFile = dbType.equalsIgnoreCase("mysql")
                    ? get("mysql-changeset.file")
                    : get("oracle-changeset.file");
        }

        System.out.println("Applying Liquibase changeset: " + changesetFile);
        System.out.println("Target DB: " + dbType.toUpperCase());

        applyChangeset(dbType, changesetFile);
    }

    private static void applyChangeset(String dbType, String changesetFile) {
        try {
            String url, username, password;
            if (dbType.equalsIgnoreCase("mysql")) {
                url = get("mysql.url");
                username = get("mysql.username");
                password = get("mysql.password");
            } else {
                url = get("oracle.url");
                username = get("oracle.username");
                password = get("oracle.password");
            }

            Connection connection = DriverManager.getConnection(url, username, password);
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));

            File changelog = new File(changesetFile);
            if (!changelog.exists()) {
                System.err.println("\u2717 Changeset file not found: " + changelog.getAbsolutePath());
                return;
            }

            File parentDir = changelog.getAbsoluteFile().getParentFile();
            if (parentDir == null) parentDir = new File(".");

            DirectoryResourceAccessor resourceAccessor = new DirectoryResourceAccessor(parentDir);

            try (Liquibase liquibase = new Liquibase(changelog.getName(), resourceAccessor, database)) {
                liquibase.update("");
            }

            System.out.println("\u2713 Liquibase update completed successfully.");

        } catch (Exception e) {
            System.err.println("\u2717 Liquibase update failed: " + e.getMessage());
            e.printStackTrace();
        }
    }
}
