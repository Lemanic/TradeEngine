package pl.tradeengine.application.service.pricealert;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.candle.Market;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarketNamesTest {

    private static final Market BTC = new Market("BTC", new Symbol("BTCUSD"), BigDecimal.ONE);
    private static final Market TAO = new Market("TAO", new Symbol("TAOBUSD"), BigDecimal.ONE);
    private static final Market GOLD = new Market("xyz:GOLD", new Symbol("GOLD"), BigDecimal.ONE);
    private static final Market ANT = new Market("xyz:ANT", new Symbol("ANTUSDC.P"), BigDecimal.ONE);
    private static final Market PEPE = new Market("kPEPE", new Symbol("PEPEUSD"), new BigDecimal("0.001"));

    private final MarketNames names = new MarketNames(List.of(BTC, TAO, GOLD, ANT, PEPE));

    @Test
    void theHyperliquidCoinInAnyCase() {
        assertThat(names.resolve("btc")).contains(BTC);
        assertThat(names.resolve("BTC")).contains(BTC);
        assertThat(names.resolve(" Tao ")).contains(TAO);
    }

    @Test
    void theCoinWithOrWithoutTheDexPrefix() {
        assertThat(names.resolve("gold")).contains(GOLD);
        assertThat(names.resolve("xyz:gold")).contains(GOLD);
        assertThat(names.resolve("ant")).contains(ANT);
    }

    @Test
    void aMarketPricedPerThousand_withOrWithoutTheK() {
        assertThat(names.resolve("pepe")).contains(PEPE);
        assertThat(names.resolve("kpepe")).contains(PEPE);
    }

    @Test
    void theApplicationSymbol_andAQuoteSuffixThatIsNotPartOfIt() {
        assertThat(names.resolve("taobusd")).contains(TAO);
        assertThat(names.resolve("antusdc.p")).contains(ANT);
        assertThat(names.resolve("btcusdt")).contains(BTC);
        assertThat(names.resolve("pepeusdt")).contains(PEPE);
    }

    @Test
    void anUnknownName() {
        assertThat(names.resolve("xrp")).isEmpty();
        assertThat(names.resolve("usd")).isEmpty();
    }

    @Test
    void aNameThatFitsTwoMarketsPointsToNeither() {
        Market spot = new Market("xyz:BTC", new Symbol("BTCSPOT"), BigDecimal.ONE);
        MarketNames clashing = new MarketNames(List.of(BTC, spot));

        assertThat(clashing.resolve("btc")).isEmpty();
        assertThat(clashing.resolve("btcusd")).contains(BTC);
        assertThat(clashing.resolve("xyz:btc")).contains(spot);
    }

    @Test
    void displayNamesAreShortAndSorted() {
        assertThat(names.displayNames()).containsExactly("ANT", "BTC", "GOLD", "PEPE", "TAO");
    }

    @Test
    void theNasdaqUnderItsCommonNames_onlyWhenItIsCollected() {
        Market nasdaq = new Market("xyz:XYZ100", new Symbol("XYZ100USDC.P"), BigDecimal.ONE);
        MarketNames withNasdaq = new MarketNames(List.of(BTC, nasdaq));

        assertThat(withNasdaq.resolve("nasdaq")).contains(nasdaq);
        assertThat(withNasdaq.resolve("NQ")).contains(nasdaq);
        assertThat(withNasdaq.resolve("ndx")).contains(nasdaq);
        assertThat(withNasdaq.resolve("xyz100")).contains(nasdaq);
        assertThat(names.resolve("nasdaq")).isEmpty();
    }
}
