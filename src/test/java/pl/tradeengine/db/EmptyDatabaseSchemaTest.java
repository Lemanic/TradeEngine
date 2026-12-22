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
 * A new machine: the migrations alone build a schema every entity validates against (ddl-auto: validate, as in
 * prod). The context coming up is the assertion — a column missing from a migration, or of the wrong type, stops it.
 *
 * <p>A new entity or column therefore needs a migration before this passes; H2 in the other tests builds the
 * schema from the entities and would never notice.
 */
@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EmptyDatabaseSchemaTest {

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        SchemaTestProperties.register(registry, TestPostgres.emptyDatabase());
    }

    @Test
    void theMigrationsRanBeforeHibernateValidatedTheEntities() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success", String.class))
                .containsExactly("1");
    }
}
