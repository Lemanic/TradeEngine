package pl.tradeengine.db;

import org.springframework.test.context.DynamicPropertyRegistry;

/** The prod database settings that matter to the schema, on top of the test profile, pointed at a test Postgres. */
final class SchemaTestProperties {

    private SchemaTestProperties() {
    }

    static void register(DynamicPropertyRegistry registry, TestPostgres.Database database) {
        registry.add("spring.datasource.url", database::jdbcUrl);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
        // As application-prod.yml: Flyway on, Hibernate only validates. The baseline settings come from
        // application.yml unchanged.
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }
}
