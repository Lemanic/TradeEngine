package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.DivergenceSignal;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.ShadowDivergence;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShadowDivergenceSignalsTest {

    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final Instant CLOSE = Instant.parse("2026-11-28T16:00:00Z");

    private final InMemoryShadowDivergenceRepository repository = new InMemoryShadowDivergenceRepository();
    private final ShadowDivergenceSignals signals = new ShadowDivergenceSignals(repository);

    private ShadowDivergence save(Timeframe tf, Direction direction, Instant close) {
        return repository.save(new ShadowDivergence(null, BTC, tf, direction, close, close.minusSeconds(7200),
                -30, -50, 100, 105, CLOSE));
    }

    @Test
    void aShadowDivergenceBecomesASignalDetectedAtItsCandleClose() {
        DivergenceSignal signal = ShadowDivergenceSignals.toSignal(save(Timeframe.H4, Direction.LONG, CLOSE));

        assertThat(signal.getId()).isNotNull();
        assertThat(signal.getSymbol()).isEqualTo(BTC);
        assertThat(signal.getTimeframe()).isEqualTo(Timeframe.H4);
        assertThat(signal.getDirection()).isEqualTo(Direction.LONG);
        assertThat(signal.getDetectedAt()).isEqualTo(CLOSE.atZone(ZoneOffset.UTC));
    }

    @Test
    void findsTheStrategysWindowExclusiveOfItsStart_likeTheTradingViewAdapter() {
        save(Timeframe.H1, Direction.LONG, CLOSE.minusSeconds(3600));
        save(Timeframe.H1, Direction.LONG, CLOSE);
        save(Timeframe.H1, Direction.SHORT, CLOSE);
        save(Timeframe.H4, Direction.LONG, CLOSE);

        ZonedDateTime since = CLOSE.minusSeconds(3600).atZone(ZoneOffset.UTC);

        assertThat(signals.findAllByDirectionSince(BTC, Timeframe.H1, Direction.LONG, since))
                .extracting(DivergenceSignal::getDetectedAt)
                .containsExactly(CLOSE.atZone(ZoneOffset.UTC));
    }

    @Test
    void everythingTheStrategyDoesNotUseFailsLoudly() {
        // gdyby DoubleDivergenceScenario kiedys zaczal wolac cos wiecej, wyjdzie to w testach
        DivergenceSignal any = ShadowDivergenceSignals.toSignal(save(Timeframe.H1, Direction.LONG, CLOSE));
        ZonedDateTime since = CLOSE.atZone(ZoneOffset.UTC);

        assertThatThrownBy(() -> signals.save(any)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(signals::findAll).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> signals.findMostRecent(BTC, Timeframe.H1, since))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> signals.findMostRecentByDirection(BTC, Timeframe.H1, Direction.LONG, since))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
