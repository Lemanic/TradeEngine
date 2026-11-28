package pl.tradeengine.config;

import org.junit.jupiter.api.Test;
import pl.tradeengine.application.service.SignalSources;
import pl.tradeengine.domain.model.SignalSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SignalSourceConfigTest {

    private static MarketDataProperties properties(boolean candlesOn, SignalSource divergences, SignalSource rest) {
        MarketDataProperties p = new MarketDataProperties();
        p.getHyperliquid().setEnabled(candlesOn);
        p.getSignals().setDivergences(divergences);
        p.getSignals().setMomentumPriceFvg(rest);
        return p;
    }

    @Test
    void byDefaultEverythingComesFromTradingView() {
        SignalSources sources = new SignalSourceConfig().signalSources(new MarketDataProperties());

        assertThat(sources).isEqualTo(SignalSources.allFromTradingView());
        assertThat(new MarketDataProperties().getSignals().isW1Fvg()).isFalse();
    }

    @Test
    void hyperliquidWithoutCandleCollectionRefusesToStart_insteadOfSilentlyLosingTheSignals() {
        assertThatThrownBy(() -> new SignalSourceConfig().signalSources(properties(false, SignalSource.HL, SignalSource.TV)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("market-data.hyperliquid.enabled");
        assertThatThrownBy(() -> new SignalSourceConfig().signalSources(properties(false, SignalSource.TV, SignalSource.HL)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void hyperliquidWithCandleCollectionIsFine() {
        SignalSources sources = new SignalSourceConfig().signalSources(properties(true, SignalSource.HL, SignalSource.HL));

        assertThat(sources.divergences()).isEqualTo(SignalSource.HL);
        assertThat(sources.momentumPriceFvg()).isEqualTo(SignalSource.HL);
    }
}
