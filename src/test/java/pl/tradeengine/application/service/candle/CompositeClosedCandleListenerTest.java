package pl.tradeengine.application.service.candle;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CompositeClosedCandleListenerTest {

    private static final Candle CANDLE = new Candle(new Symbol("BTCUSD"), Timeframe.H1,
            Instant.parse("2026-11-28T10:00:00Z"), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
            BigDecimal.ONE);

    private static final class Recording implements ClosedCandleListener {
        final List<String> calls = new ArrayList<>();
        final boolean fail;

        Recording(boolean fail) {
            this.fail = fail;
        }

        @Override
        public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
            calls.add("warmUp " + timeframe);
            if (fail) {
                throw new IllegalStateException("boom");
            }
        }

        @Override
        public void onClosed(Candle candle) {
            calls.add("closed " + candle.timeframe());
            if (fail) {
                throw new IllegalStateException("boom");
            }
        }
    }

    @Test
    void everyListenerGetsEveryCandle_evenWhenAnEarlierOneFails() {
        Recording failing = new Recording(true);
        Recording healthy = new Recording(false);
        CompositeClosedCandleListener composite = new CompositeClosedCandleListener(List.of(failing, healthy));

        composite.warmUp(CANDLE.symbol(), Timeframe.H1, List.of(CANDLE));
        composite.onClosed(CANDLE);

        assertThat(failing.calls).containsExactly("warmUp H1", "closed H1");
        assertThat(healthy.calls).containsExactly("warmUp H1", "closed H1");
    }
}
