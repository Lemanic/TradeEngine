package pl.tradeengine.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import pl.tradeengine.domain.model.AlertMode;
import pl.tradeengine.domain.model.BiasStatus;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.FvgKind;
import pl.tradeengine.domain.model.FvgStatus;
import pl.tradeengine.domain.model.Timeframe;

import javax.sql.DataSource;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The migrations on a real PostgreSQL, configured exactly as application.yml configures them in prod.
 *
 * <p>Two starting points matter: an empty database (a new machine, CI) and the prod that existed before Flyway,
 * reproduced — worse than it is believed to be — by {@code db/pre-flyway-prod.sql}. That V1 also matches the
 * entities is checked by Hibernate itself in {@link EmptyDatabaseSchemaTest} and {@link PreFlywayProdSchemaTest}.
 */
class FlywayMigrationTest {

    private static final Pattern QUOTED = Pattern.compile("'([^']*)'");

    @Test
    void anEmptyDatabaseGetsV1WithoutABaseline() {
        DataSource db = TestPostgres.emptyDatabase().dataSource();

        MigrateResult result = prodFlyway(db).migrate();

        assertThat(result.success).isTrue();
        assertThat(history(db)).containsExactly(tuple("1", "SQL", true));
    }

    @Test
    void thePreFlywayProdIsBaselinedAtZeroSoThatV1StillRunsOnIt() {
        DataSource db = TestPostgres.databaseFrom("db/pre-flyway-prod.sql").dataSource();

        MigrateResult result = prodFlyway(db).migrate();

        assertThat(result.success).isTrue();
        assertThat(history(db)).containsExactly(tuple("0", "BASELINE", true), tuple("1", "SQL", true));
    }

    @Test
    void theRowsOfThePreFlywayProdSurvive() {
        DataSource db = TestPostgres.databaseFrom("db/pre-flyway-prod.sql").dataSource();
        JdbcTemplate jdbc = new JdbcTemplate(db);

        prodFlyway(db).migrate();

        assertThat(jdbc.queryForList("SELECT symbol, timeframe, direction FROM divergence_signal"))
                .containsExactly(Map.of("symbol", "BTCUSDT", "timeframe", "H4", "direction", "LONG"));
        assertThat(jdbc.queryForObject("SELECT status FROM fvg_zone", String.class)).isEqualTo("OBSOLETE_STATUS");
        assertThat(jdbc.queryForObject("SELECT status FROM market_bias", String.class)).isEqualTo("BULLISH");
        assertThat(jdbc.queryForObject("SELECT amount FROM portfolio_deposit", String.class)).isEqualTo("1000.00");
    }

    @Test
    void columnsAddedAfterATableReachItsOldRowsWithTheirDefault() {
        DataSource db = TestPostgres.databaseFrom("db/pre-flyway-prod.sql").dataSource();
        JdbcTemplate jdbc = new JdbcTemplate(db);

        prodFlyway(db).migrate();

        assertThat(jdbc.queryForObject("SELECT variant FROM accumulation_dry_run_trade", String.class))
                .as("rows from before the column are the first dry run's").isEqualTo("H4");
        assertThat(jdbc.queryForList("SELECT symbol, quote_symbol FROM price_alert"))
                .as("an alert from before ratios is a plain price alert").singleElement()
                .satisfies(row -> {
                    assertThat(row.get("symbol")).isEqualTo("BTC");
                    assertThat(row.get("quote_symbol")).isNull();
                });
    }

    @Test
    void aTableThatNeverReachedProdIsCreated() {
        DataSource db = TestPostgres.databaseFrom("db/pre-flyway-prod.sql").dataSource();

        prodFlyway(db).migrate();

        assertThat(tables(db)).contains("pair_stop", "pair_stop_change");
    }

    @Test
    void anOldEnumCheckIsReplacedWhateverItWasCalled() {
        DataSource db = TestPostgres.databaseFrom("db/pre-flyway-prod.sql").dataSource();
        JdbcTemplate jdbc = new JdbcTemplate(db);

        prodFlyway(db).migrate();

        assertThat(checkNames(db, "divergence_signal"))
                .containsExactlyInAnyOrder("divergence_signal_timeframe_check", "divergence_signal_direction_check");
        jdbc.update("INSERT INTO divergence_signal (symbol, timeframe, direction) VALUES ('TAOUSDT', 'D3', 'SHORT')");
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO divergence_signal (symbol, timeframe, direction) VALUES ('TAOUSDT', 'H6', 'SHORT')"))
                .as("still a CHECK, only a complete one").hasMessageContaining("divergence_signal_timeframe_check");
    }

    @Test
    void aRowWithAValueNoEnumHasAnyMoreDoesNotStopTheMigration() {
        DataSource db = TestPostgres.databaseFrom("db/pre-flyway-prod.sql").dataSource();
        JdbcTemplate jdbc = new JdbcTemplate(db);

        prodFlyway(db).migrate();

        assertThat(jdbc.queryForObject(
                "SELECT convalidated FROM pg_constraint WHERE conname = 'fvg_zone_status_check'", Boolean.class))
                .as("NOT VALID: new rows are checked, the old ones are left alone").isFalse();
        assertThatThrownBy(() -> jdbc.update("UPDATE fvg_zone SET status = 'OBSOLETE_STATUS2'"))
                .hasMessageContaining("fvg_zone_status_check");
    }

    @Test
    void v1RunAgainOnItsOwnResultChangesNothing() {
        DataSource db = TestPostgres.databaseFrom("db/pre-flyway-prod.sql").dataSource();
        prodFlyway(db).migrate();
        List<Map<String, Object>> columnsBefore = columns(db);
        List<Map<String, Object>> constraintsBefore = constraints(db);

        // The same V1 once more, as prod gets it: a non-empty schema, baseline 0. A history table of its own,
        // otherwise Flyway would know V1 is done and run nothing.
        MigrateResult again = Flyway.configure().dataSource(db)
                .baselineOnMigrate(true).baselineVersion("0").table("flyway_rerun_history")
                .load().migrate();

        assertThat(again.migrationsExecuted).isEqualTo(1);
        assertThat(columns(db)).isEqualTo(columnsBefore);
        assertThat(constraints(db)).isEqualTo(constraintsBefore);
    }

    /**
     * The four oldest tables keep Hibernate's enum CHECKs, so an enum value added in Java fails there on INSERT —
     * while the application starts clean, because validate does not read CHECKs. This fails first: add a
     * migration replacing that column's CHECK (see the DO block in V1).
     */
    @Test
    void everyEnumCheckAllowsExactlyTheValuesOfItsEnum() {
        DataSource db = TestPostgres.emptyDatabase().dataSource();
        prodFlyway(db).migrate();

        Map<String, Class<? extends Enum<?>>> enumColumns = Map.of(
                "divergence_signal.timeframe", Timeframe.class,
                "divergence_signal.direction", Direction.class,
                "fvg_zone.timeframe", Timeframe.class,
                "fvg_zone.direction", Direction.class,
                "fvg_zone.kind", FvgKind.class,
                "fvg_zone.status", FvgStatus.class,
                "fvg_zone.alert_mode", AlertMode.class,
                "market_bias.timeframe", Timeframe.class,
                "market_bias.status", BiasStatus.class,
                "swing_point.timeframe", Timeframe.class);

        enumColumns.forEach((column, enumType) -> {
            String constraint = column.replace('.', '_') + "_check";
            String definition = new JdbcTemplate(db).queryForObject(
                    "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = ?", String.class, constraint);
            assertThat(quotedValues(definition)).as(constraint).isEqualTo(names(enumType));
        });
    }

    /** Flyway as Spring Boot builds it in prod: default location, the baseline settings of application.yml. */
    private static Flyway prodFlyway(DataSource db) {
        Properties spring = TestPostgres.flywayProperties();
        return Flyway.configure().dataSource(db)
                .baselineOnMigrate(Boolean.parseBoolean(spring.getProperty("spring.flyway.baseline-on-migrate")))
                .baselineVersion(spring.getProperty("spring.flyway.baseline-version"))
                .load();
    }

    private static List<org.assertj.core.groups.Tuple> history(DataSource db) {
        return new JdbcTemplate(db).query(
                "SELECT version, type, success FROM flyway_schema_history ORDER BY installed_rank",
                (rs, i) -> tuple(rs.getString(1), rs.getString(2), rs.getBoolean(3)));
    }

    private static List<String> tables(DataSource db) {
        return new JdbcTemplate(db).queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()", String.class);
    }

    private static List<String> checkNames(DataSource db, String table) {
        return new JdbcTemplate(db).queryForList(
                "SELECT conname FROM pg_constraint WHERE contype = 'c' AND conrelid = to_regclass(?)",
                String.class, table);
    }

    private static List<Map<String, Object>> columns(DataSource db) {
        return new JdbcTemplate(db).queryForList("""
                SELECT table_name, column_name, data_type, character_maximum_length, numeric_precision, numeric_scale,
                       is_nullable, column_default
                FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name NOT LIKE 'flyway%'
                ORDER BY table_name, column_name""");
    }

    private static List<Map<String, Object>> constraints(DataSource db) {
        return new JdbcTemplate(db).queryForList("""
                SELECT conrelid::regclass::text AS table_name, conname, pg_get_constraintdef(oid) AS definition
                FROM pg_constraint
                WHERE connamespace = current_schema()::regnamespace AND conrelid::regclass::text NOT LIKE 'flyway%'
                ORDER BY 1, 2""");
    }

    private static Set<String> quotedValues(String definition) {
        Matcher matcher = QUOTED.matcher(definition);
        Set<String> values = new java.util.TreeSet<>();
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    private static Set<String> names(Class<? extends Enum<?>> enumType) {
        return Arrays.stream(enumType.getEnumConstants()).map(Enum::name)
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }
}
