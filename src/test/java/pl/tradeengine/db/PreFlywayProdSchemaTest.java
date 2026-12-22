package pl.tradeengine.db;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The first start of the prod jar with Flyway, reproduced: Spring Boot runs the migrations on the pre-Flyway
 * database ({@code db/pre-flyway-prod.sql}) and then Hibernate validates every entity against the result, with
 * ddl-auto: validate as in prod. The context coming up is the main assertion.
 */
@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class PreFlywayProdSchemaTest {

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        SchemaTestProperties.register(registry, TestPostgres.databaseFrom("db/pre-flyway-prod.sql"));
    }

    @Test
    void flywayBaselinedTheExistingSchemaAndThenRanV1() {
        assertThat(jdbc.queryForList(
                "SELECT version || ' ' || type FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class))
                .containsExactly("0 BASELINE", "1 SQL");
    }

    @Test
    void valuesTheOldChecksRejectedCanBeStoredNow() {
        jdbc.update("INSERT INTO divergence_signal (symbol, timeframe, direction) VALUES ('TAOUSDT', 'D3', 'SHORT')");
        jdbc.update("""
                INSERT INTO fvg_zone (symbol, timeframe, direction, kind, status, alert_mode)
                VALUES ('TAOUSDT', 'H12', 'LONG', 'IFVG', 'INVALIDATED', 'EXPIRED')""");
        jdbc.update("INSERT INTO market_bias (symbol, timeframe, status) VALUES ('TAOUSDT', 'M30', 'UNKNOWN')");
        jdbc.update("INSERT INTO swing_point (symbol, timeframe, type) VALUES ('TAOUSDT', 'H2', 'HIGH')");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM divergence_signal", Integer.class)).isEqualTo(2);
    }
}
