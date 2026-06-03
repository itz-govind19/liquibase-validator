package com.validator;

import jakarta.persistence.Entity;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.tool.schema.spi.*;
import org.hibernate.tool.schema.TargetType;
import org.reflections.Reflections;
import org.reflections.util.ConfigurationBuilder;

import java.io.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

public class SchemaAutoUpdate {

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
                is = SchemaAutoUpdate.class.getClassLoader().getResourceAsStream("application.properties");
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
        String entityPackage = get("entity.package");
        String entityClassesDir = get("entity.classes.dir");

        Map<String, Object> props = buildHibernateProps(dbType);

        System.out.println("Running Hibernate schema update for: " + dbType.toUpperCase());
        System.out.println("Entity package: " + entityPackage);
        System.out.println("Classes dir: " + entityClassesDir);

        runUpdate(props, entityPackage, entityClassesDir);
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
            String dbName = extractDbName(url);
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

    private static String extractDbName(String url) {
        int slashIdx = url.lastIndexOf('/');
        if (slashIdx < 0) return null;
        String tail = url.substring(slashIdx + 1);
        int paramIdx = tail.indexOf('?');
        return paramIdx > 0 ? tail.substring(0, paramIdx) : tail;
    }

    private static void runUpdate(Map<String, Object> props, String entityPackage, String entityClassesDir) {
        StandardServiceRegistry serviceRegistry = null;
        try {
            File classesDir = new File(entityClassesDir);
            List<URL> urls = new ArrayList<>();
            if (classesDir.getName().endsWith(".jar")) {
                urls.add(new URL("jar:" + classesDir.toURI().toURL() + "!/BOOT-INF/classes/"));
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

            URLClassLoader classLoader = new URLClassLoader(urls.toArray(new URL[0]), Thread.currentThread().getContextClassLoader());
            Thread.currentThread().setContextClassLoader(classLoader);

            serviceRegistry = new StandardServiceRegistryBuilder()
                    .applySettings(props)
                    .addService(org.hibernate.boot.registry.classloading.spi.ClassLoaderService.class,
                            new org.hibernate.boot.registry.classloading.internal.ClassLoaderServiceImpl(classLoader))
                    .build();

            MetadataSources metadataSources = new MetadataSources(serviceRegistry);

            Set<Class<?>> entities;
            if (classesDir.getName().endsWith(".jar")) {
                entities = scanEntitiesFromJar(classesDir, entityPackage, classLoader);
            } else {
                Reflections reflections = new Reflections(
                        new ConfigurationBuilder().addUrls(classesDir.toURI().toURL()).addClassLoaders(classLoader));
                entities = reflections.getTypesAnnotatedWith(Entity.class).stream()
                        .filter(c -> c.getName().startsWith(entityPackage)).collect(Collectors.toSet());
            }

            for (Class<?> e : entities) metadataSources.addAnnotatedClass(e);
            System.out.println("Loaded entities: " + entities.size());

            Metadata metadata = metadataSources.buildMetadata();

            SchemaManagementTool schemaTool = serviceRegistry.getService(SchemaManagementTool.class);

            ExecutionOptions executionOptions = new ExecutionOptions() {
                @Override public Map getConfigurationValues() { return props; }
                @Override public boolean shouldManageNamespaces() { return false; }
                @Override public ExceptionHandler getExceptionHandler() {
                    return (commandAcceptanceException) -> {
                        System.err.println("  [WARN] " + commandAcceptanceException.getMessage());
                    };
                }
                @Override public SchemaFilter getSchemaFilter() { return SchemaFilter.ALL; }
            };

            // SchemaMigrator: creates missing tables, adds missing columns, leaves existing untouched
            schemaTool.getSchemaMigrator(props).doMigration(
                    metadata, executionOptions, ContributableMatcher.ALL,
                    new TargetDescriptor() {
                        @Override public EnumSet<TargetType> getTargetTypes() {
                            return EnumSet.of(TargetType.DATABASE);
                        }
                        @Override public ScriptTargetOutput getScriptTargetOutput() { return null; }
                    });

            System.out.println("\u2713 Schema update completed. Missing tables created, missing columns added.");

        } catch (Exception e) {
            System.err.println("\u2717 Schema update failed: " + e.getMessage());
            e.printStackTrace();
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
                if (name.startsWith("BOOT-INF/classes/")) {
                    name = name.substring("BOOT-INF/classes/".length());
                }
                if (name.endsWith(".class") && name.startsWith(packagePath)) {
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
}
