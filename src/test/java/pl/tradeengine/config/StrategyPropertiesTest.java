package pl.tradeengine.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import pl.tradeengine.domain.model.Timeframe;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.tradeengine.domain.model.Timeframe.D1;
import static pl.tradeengine.domain.model.Timeframe.D2;
import static pl.tradeengine.domain.model.Timeframe.D3;
import static pl.tradeengine.domain.model.Timeframe.H1;
import static pl.tradeengine.domain.model.Timeframe.H12;
import static pl.tradeengine.domain.model.Timeframe.H2;
import static pl.tradeengine.domain.model.Timeframe.H4;
import static pl.tradeengine.domain.model.Timeframe.H8;
import static pl.tradeengine.domain.model.Timeframe.M15;
import static pl.tradeengine.domain.model.Timeframe.M30;
import static pl.tradeengine.domain.model.Timeframe.W1;

/**
 * Wiaze sekcje {@code app} z prawdziwych plikow profili, tym samym Binderem, ktorego uzywa
 * Spring. Profil prod nie startuje w zadnym tescie, wiec bez tego literowka w interwale albo
 * zgubiony wpis wychodzi dopiero na produkcji — a ScenarioRegistry pomija interwal, ktorego nie
 * ma w YAML, bez slowa w logu.
 */
class StrategyPropertiesTest {

    private static final List<Timeframe> DOUBLE_DIVERGENCE_TIMEFRAMES =
            List.of(M15, M30, H1, H2, H4, H8, H12, D1, D2, D3, W1);

    @Test
    void shouldBindTheDoubleDivergenceTimeframes_fromTheProdProfile() throws IOException {
        StrategyProperties.StrategyConfig config = strategy(bind("application-prod.yml"), "DOUBLE_DIVERGENCE_STRATEGY");

        assertThat(config.isEnabled()).isTrue();
        assertThat(config.getTimeframes()).containsExactlyElementsOf(DOUBLE_DIVERGENCE_TIMEFRAMES);
    }

    @Test
    void shouldKeepTheDevProfileOnTheSameTimeframes_evenWhileTheStrategyIsOffThere() throws IOException {
        // W dev strategia jest wylaczona, ale lista ma byc ta sama — inaczej wlaczenie jej lokalnie
        // testuje inny zestaw interwalow niz produkcja.
        StrategyProperties.StrategyConfig config = strategy(bind("application-dev.yml"), "DOUBLE_DIVERGENCE_STRATEGY");

        assertThat(config.getTimeframes()).containsExactlyElementsOf(DOUBLE_DIVERGENCE_TIMEFRAMES);
    }

    @Test
    void shouldBindEveryStrategyOfBothProfiles_withNoUnknownTimeframe() throws IOException {
        // Nieznany kod (np. "2D" zamiast "D2") wywala bind z wyjatkiem — ten test wylapuje to
        // przed wdrozeniem, a nie przy starcie aplikacji.
        for (String file : List.of("application-prod.yml", "application-dev.yml")) {
            StrategyProperties properties = bind(file);

            assertThat(properties.getStrategies()).as(file).isNotEmpty();
            for (StrategyProperties.StrategyConfig config : properties.getStrategies()) {
                assertThat(config.getTimeframes()).as("%s: %s", file, config.getName())
                        .isNotEmpty()
                        .doesNotContainNull();
            }
        }
    }

    private static StrategyProperties bind(String file) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(file, new ClassPathResource(file));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bind("app", StrategyProperties.class)
                .orElseThrow(() -> new AssertionError("no app section in " + file));
    }

    private static StrategyProperties.StrategyConfig strategy(StrategyProperties properties, String name) {
        return properties.getStrategies().stream()
                .filter(config -> name.equals(config.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + name + " in app.strategies"));
    }
}
