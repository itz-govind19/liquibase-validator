package com.validator;

import jakarta.persistence.Entity;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.tool.schema.internal.HibernateSchemaManagementTool;
import org.hibernate.tool.schema.spi.ContributableMatcher;
import org.hibernate.tool.schema.spi.ExecutionOptions;
import org.hibernate.tool.schema.spi.SchemaFilter;
import org.hibernate.tool.schema.spi.SchemaManagementTool;
import org.reflections.Reflections;
import org.reflections.util.ConfigurationBuilder;

import java.io.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

public class ValidateSchema {

    private static Properties config = new Properties();

    static {
        try {
            String externalConfig = System.getProperty("config.file");

            InputStream is;

            if (externalConfig != null) {
                is = new FileInputStream(externalConfig);
            } else {
                is = ValidateSchema.class.getClassLoader()
                        .getResourceAsStream("application.properties");
            }

            if (is == null) {
                throw new RuntimeException("application.properties not found");
            }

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
        String entityPackage = get("entity.package");
        String entityClassesDir = get("entity.classes.dir");
        String ignoreFile = config.getProperty("ignore.file", "");

        Map<String, Object> props = buildHibernateProps(dbType);

        System.out.println("Starting schema validation for: " + dbType.toUpperCase());

        ValidationResult result = validateWithMetadata(props, entityPackage, entityClassesDir, ignoreFile);
        List<SchemaMismatch> mismatches = result.mismatches;
        Metadata metadata = result.metadata;

        if (mismatches == null || mismatches.isEmpty()) {
            System.out.println("\u2713 No schema mismatches found.");
            return;
        }

        List<SchemaMismatch> validRecords = SchemaReportReader.getValidRecords(mismatches);
        List<SchemaMismatch> filtered = validRecords.stream()
                .filter(m -> !(m.getMismatchType().equals(MismatchType.PRECISION_MISMATCH)))
                .collect(Collectors.toList());

        System.out.println("\u2717 Mismatches found: " + filtered.size());

        if (dbType.equalsIgnoreCase("mysql")) {
            SchemaReportReader.writeJson(filtered, get("mysql-report.file"));
            ChangesetGenerator.generate(filtered, metadata, dbType, get("mysql-changeset.file"));
        } else {
            SchemaReportReader.writeJson(filtered, get("oracle-report.file"));
            ChangesetGenerator.generate(filtered, metadata, dbType, get("oracle-changeset.file"));
        }
    }

    private static Map<String, Object> buildHibernateProps(String dbType) {
        Map<String, Object> props = new HashMap<>();
        if (dbType.equalsIgnoreCase("mysql")) {
            String url = get("mysql.url");
            props.put("hibernate.dialect", get("mysql.dialect"));
            props.put("hibernate.connection.driver_class", get("mysql.driver"));
            props.put("hibernate.connection.url", url);
            props.put("hibernate.connection.username", get("mysql.username"));
            props.put("hibernate.connection.password", get("mysql.password"));
            // Extract DB name from URL to avoid "More than one table found" errors
            String dbName = extractMysqlDbName(url);
            if (dbName != null) {
                props.put("hibernate.default_catalog", dbName);
            }
        } else {
            props.put("hibernate.dialect", get("oracle.dialect"));
            props.put("hibernate.connection.driver_class", get("oracle.driver"));
            props.put("hibernate.connection.url", get("oracle.url"));
            props.put("hibernate.connection.username", get("oracle.username"));
            props.put("hibernate.connection.password", get("oracle.password"));
            props.put("hibernate.default_schema", get("oracle.username"));
        }
        return props;
    }

    private static String extractMysqlDbName(String url) {
        // jdbc:mysql://host:port/dbname?params
        int slashIdx = url.lastIndexOf('/');
        if (slashIdx < 0) return null;
        String tail = url.substring(slashIdx + 1);
        int paramIdx = tail.indexOf('?');
        return paramIdx > 0 ? tail.substring(0, paramIdx) : tail;
    }

    private static ValidationResult validateWithMetadata(Map<String, Object> props, String entityPackage,
            String entityClassesDir, String ignoreFile) {
        StandardServiceRegistry serviceRegistry = null;
        try {
            File classesDir = new File(entityClassesDir);
            List<URL> urls = new ArrayList<>();
            if (classesDir.getName().endsWith(".jar") || classesDir.getName().endsWith(".war")) {
                // For Spring Boot fat JARs or WAR files
                String classesPrefix = classesDir.getName().endsWith(".war") ? "WEB-INF/classes/" : "BOOT-INF/classes/";
                urls.add(new URL("jar:" + classesDir.toURI().toURL() + "!/" + classesPrefix));
                urls.add(classesDir.toURI().toURL());
            } else {
                urls.add(classesDir.toURI().toURL());
            }

            String extraCp = config.getProperty("entity.extra.classpath", "").trim();
            if (!extraCp.isEmpty()) {
                for (String entry : extraCp.split(",")) {
                    urls.add(new File(entry.trim()).toURI().toURL());
                }
            }

            URLClassLoader classLoader = new URLClassLoader(
                    urls.toArray(new URL[0]),
                    Thread.currentThread().getContextClassLoader()
            );
            Thread.currentThread().setContextClassLoader(classLoader);

            serviceRegistry = new StandardServiceRegistryBuilder()
                    .applySettings(props)
                    .addService(org.hibernate.boot.registry.classloading.spi.ClassLoaderService.class,
                            new org.hibernate.boot.registry.classloading.internal.ClassLoaderServiceImpl(classLoader))
                    .build();
            MetadataSources metadataSources = new MetadataSources(serviceRegistry);

            Set<Class<?>> entities;
            if (classesDir.getName().endsWith(".jar") || classesDir.getName().endsWith(".war")) {
                entities = scanEntitiesFromJar(classesDir, entityPackage, classLoader);
            } else {
                Reflections reflections = new Reflections(
                        new ConfigurationBuilder()
                                .addUrls(classesDir.toURI().toURL())
                                .addClassLoaders(classLoader)
                );
                entities = reflections.getTypesAnnotatedWith(Entity.class);
                entities = entities.stream()
                        .filter(c -> c.getName().startsWith(entityPackage))
                        .collect(Collectors.toSet());
            }

            for (Class<?> e : entities) metadataSources.addAnnotatedClass(e);
            System.out.println("Loaded entities: " + entities.size());

            Metadata metadata = metadataSources.buildMetadata();
            Set<String> ignored = loadIgnored(ignoreFile);

            ExecutionOptions executionOptions = new ExecutionOptions() {
                @Override public Map getConfigurationValues() { return new HashMap(); }
                @Override public boolean shouldManageNamespaces() { return true; }
                @Override public org.hibernate.tool.schema.spi.ExceptionHandler getExceptionHandler() {
                    return org.hibernate.tool.schema.internal.ExceptionHandlerHaltImpl.INSTANCE;
                }
                @Override public SchemaFilter getSchemaFilter() { return SchemaFilter.ALL; }
            };

            SchemaManagementTool schemaTool = serviceRegistry.getService(SchemaManagementTool.class);

            // Get a JDBC connection for ENUM verification
            String url = (String) props.get("hibernate.connection.url");
            String user = (String) props.get("hibernate.connection.username");
            String pass = (String) props.get("hibernate.connection.password");
            Connection connection = DriverManager.getConnection(url, user, pass);

            SchemaValidatorImpl validator = new SchemaValidatorImpl((HibernateSchemaManagementTool) schemaTool, ignored, connection);
            validator.doValidation(metadata, executionOptions, ContributableMatcher.ALL);
            connection.close();
            List<SchemaMismatch> mismatches = validator.getMismatches();
            return new ValidationResult(mismatches, metadata);


        } catch (Exception e) {
            e.printStackTrace();
            return new ValidationResult(Collections.emptyList(), null);
        } finally {
            if (serviceRegistry != null) StandardServiceRegistryBuilder.destroy(serviceRegistry);
        }
    }

    private static Set<Class<?>> scanEntitiesFromJar(File jarFile, String entityPackage, ClassLoader classLoader) throws Exception {
        Set<Class<?>> entities = new HashSet<>();
        String packagePath = entityPackage.replace('.', '/');
        try (JarFile jar = new JarFile(jarFile)) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                // Strip Spring Boot fat JAR or WAR prefix
                if (name.startsWith("BOOT-INF/classes/")) {
                    name = name.substring("BOOT-INF/classes/".length());
                } else if (name.startsWith("WEB-INF/classes/")) {
                    name = name.substring("WEB-INF/classes/".length());
                }
                if (name.endsWith(".class") && name.contains(packagePath)) {
                    String className = name.replace('/', '.').replace(".class", "");
                    try {
                        Class<?> cls = classLoader.loadClass(className);
                        if (cls.isAnnotationPresent(Entity.class)) {
                            entities.add(cls);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return entities;
    }

    private static Set<String> loadIgnored(String ignoreFile) {
        Set<String> set = new HashSet<>();
        if (ignoreFile == null || ignoreFile.isEmpty()) return set;
        try (BufferedReader br = new BufferedReader(new FileReader(ignoreFile))) {
            String line;
            while ((line = br.readLine()) != null) set.add(line.trim());
        } catch (Exception ignored) {}
        return set;
    }
}
