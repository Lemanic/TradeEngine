package pl.tradeengine.db;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A real PostgreSQL for the migration tests — the CHECKs, DO blocks and IF NOT EXISTS of the migrations mean
 * nothing on H2. Binaries come from Maven Central (zonky), so it runs without Docker, here and in CI.
 *
 * <p>One server per JVM, a new database per call, so test classes never see each other's tables.
 */
final class TestPostgres {

    private static final AtomicInteger DATABASES = new AtomicInteger();
    private static EmbeddedPostgres server;

    private TestPostgres() {
    }

    /** A new, empty database. */
    static Database emptyDatabase() {
        String name = "te_" + DATABASES.incrementAndGet();
        try (Connection connection = server().getPostgresDatabase().getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create database " + name, e);
        }
        return new Database(server().getDatabase("postgres", name), server().getJdbcUrl("postgres", name));
    }

    /** A new database with the classpath script run in it. */
    static Database databaseFrom(String classpathScript) {
        Database database = emptyDatabase();
        try (Connection connection = database.dataSource().getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource(classpathScript));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot run " + classpathScript, e);
        }
        return database;
    }

    /** {@code spring.flyway.*} exactly as application.yml sets it — the tests must not keep a copy of it. */
    static Properties flywayProperties() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties all = yaml.getObject();
        if (all == null) {
            throw new UncheckedIOException(new IOException("application.yml not on the classpath"));
        }
        Properties flyway = new Properties();
        // YAML gives Boolean and Integer values, which getProperty / stringPropertyNames silently skip.
        all.forEach((key, value) -> {
            if (key.toString().startsWith("spring.flyway.")) {
                flyway.setProperty(key.toString(), String.valueOf(value));
            }
        });
        return flyway;
    }

    private static synchronized EmbeddedPostgres server() {
        if (server == null) {
            try {
                server = EmbeddedPostgres.builder().start();
            } catch (IOException e) {
                throw new UncheckedIOException("Embedded PostgreSQL did not start", e);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    server.close();
                } catch (IOException ignored) {
                    // the JVM is going away anyway
                }
            }));
        }
        return server;
    }

    record Database(DataSource dataSource, String jdbcUrl) {
    }
}
