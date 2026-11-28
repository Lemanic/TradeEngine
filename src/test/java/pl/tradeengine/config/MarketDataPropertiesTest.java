package pl.tradeengine.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Market;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wiaze {@code market-data} z prawdziwych plikow profili. Lista rynkow prod to wynik ustalen
 * z 2026-11-28 (docs/tradingview-to-hyperliquid.md) — test pilnuje, zeby nikt jej po cichu nie
 * zgubil ani nie pomylil mnoznika rynkow wycenianych za 1000 sztuk.
 */
class MarketDataPropertiesTest {

    /** 40 rynkow uzgodnionych 2026-11-28 — ta sama lista co w scripts/hyperliquid_markets.py. */
    private static final List<String> PROD_COINS = List.of(
            "xyz:XYZ100", "xyz:GOLD", "xyz:ANT", "xyz:SPCX", "xyz:SMSN",
            "TAO", "ETH", "HYPE", "AAVE", "ALGO", "ASTER", "BCH", "BNB", "kBONK", "CAKE", "CRV", "DASH", "DOGE",
            "FARTCOIN", "FET", "kFLOKI", "HBAR", "ICP", "INJ", "KAS", "LINK", "LIT", "LTC", "NEAR", "ONDO",
            "PENGU", "kPEPE", "PURR", "RENDER", "SKY", "SUI", "SUPER", "TRB", "VIRTUAL", "XLM");

    private static MarketDataProperties bind(String file) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(file, new ClassPathResource(file));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bind("market-data", MarketDataProperties.class)
                .orElseThrow(() -> new AssertionError("no market-data section in " + file));
    }

    @Test
    void prodCollectsTheFortyAgreedMarkets_andIsSwitchedOn() throws IOException {
        MarketDataProperties.Hyperliquid prod = bind("application-prod.yml").getHyperliquid();

        assertThat(prod.isEnabled()).isTrue();
        assertThat(prod.getMarkets()).extracting(MarketDataProperties.MarketEntry::getCoin)
                .containsExactlyInAnyOrderElementsOf(PROD_COINS);
    }

    @Test
    void prodMarketsPassTheStartupValidation_withUniqueSymbols() throws IOException {
        List<Market> markets = MarketDataConfig.markets(bind("application-prod.yml").getHyperliquid().getMarkets());

        assertThat(markets).hasSize(40);
        assertThat(markets).extracting(m -> m.symbol().code()).doesNotHaveDuplicates().doesNotContainNull();
    }

    @Test
    void onlyTheThousandTokenMarketsHaveAMultiplier() throws IOException {
        for (MarketDataProperties.MarketEntry entry : bind("application-prod.yml").getHyperliquid().getMarkets()) {
            BigDecimal expected = entry.getCoin().startsWith("k") ? new BigDecimal("0.001") : BigDecimal.ONE;
            assertThat(entry.getPriceMultiplier()).as(entry.getCoin()).isEqualByComparingTo(expected);
        }
    }

    @Test
    void devIsOffByDefault_andItsMarketsAreASubsetOfProd() throws IOException {
        MarketDataProperties.Hyperliquid dev = bind("application-dev.yml").getHyperliquid();

        assertThat(dev.isEnabled()).isFalse();
        assertThat(dev.getMarkets()).extracting(MarketDataProperties.MarketEntry::getCoin).isSubsetOf(PROD_COINS);
        MarketDataConfig.markets(dev.getMarkets());
    }

    @Test
    void defaultsMatchTheDocumentedBudgetAndRetention() {
        MarketDataProperties.Hyperliquid defaults = new MarketDataProperties().getHyperliquid();

        assertThat(defaults.isEnabled()).isFalse();
        assertThat(defaults.getRequestWeightPerMinute()).isEqualTo(900);
        assertThat(defaults.getHistoryCandles()).isEqualTo(5000);
        assertThat(defaults.getCloseGrace()).isEqualTo(Duration.ofSeconds(5));
        assertThat(defaults.getRetention()).containsExactlyInAnyOrderEntriesOf(Map.of(
                Timeframe.M5, Duration.ofDays(30), Timeframe.M15, Duration.ofDays(365),
                Timeframe.M30, Duration.ofDays(365)));
    }
}
