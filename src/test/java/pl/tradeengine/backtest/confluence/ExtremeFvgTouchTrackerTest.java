package pl.tradeengine.backtest.confluence;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.confluence.ExtremeFvgTouchTracker.Touch;
import pl.tradeengine.domain.model.Timeframe;

import java.time.ZonedDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static pl.tradeengine.TestFixtures.candle;

class ExtremeFvgTouchTrackerTest {

    private static final ZonedDateTime T0 = ZonedDateTime.parse("2026-12-05T00:00:00Z");

    private final ExtremeFvgTouchTracker tracker = new ExtremeFvgTouchTracker();
    private int bar;

    private Optional<Touch> next(double open, double high, double low, double close) {
        return tracker.onCandle(candle(Timeframe.H1, T0.plusHours(bar++), open, high, low, close));
    }

    /** A move down leaving bearish FVGs [96, 100] (bar 2) and then [90, 92] (bar 3), low 85. */
    private void moveDownWithTwoGaps() {
        next(108, 110, 100, 101);
        next(101, 101, 92, 93);
        next(93, 96, 88, 89);    // [96, 100]
        next(89, 90, 85, 86);    // [90, 92]
    }

    @Test
    void bounceToTheLowestGap_isATouch() {
        moveDownWithTwoGaps();
        assertThat(next(86, 89, 86, 88.5)).isEmpty();   // 89 is below 90

        assertThat(next(88.5, 90.5, 88, 90)).hasValueSatisfying(t -> {
            assertThat(t.timeframe()).isEqualTo(Timeframe.H1);
            assertThat(t.lower()).isEqualTo(90);
            assertThat(t.upper()).isEqualTo(92);
            assertThat(t.time()).isEqualTo(T0.plusHours(6));
            assertThat(t.start()).isEqualTo(T0.plusHours(1));
        });
    }

    @Test
    void aWickExactlyToTheLowerEdge_counts() {
        moveDownWithTwoGaps();

        assertThat(next(86, 90, 86, 88)).isPresent();
    }

    @Test
    void theHigherGapsOfTheSameMove_doNotCount() {
        moveDownWithTwoGaps();
        next(86, 91, 86, 90);   // reaches [90, 92]

        assertThat(next(90, 97, 89, 96)).isEmpty();   // into [96, 100] too
    }

    @Test
    void aNewLowerGap_takesOver() {
        moveDownWithTwoGaps();
        assertThat(next(86, 87, 80, 81)).isEmpty();   // bar 2 low 88 vs 87: a new, lower gap [87, 88]

        assertThat(next(81, 87.5, 81, 87)).hasValueSatisfying(t -> assertThat(t.lower()).isEqualTo(87));
        assertThat(next(87, 91, 86, 90)).isEmpty();   // the older [90, 92] no longer counts
    }

    @Test
    void theBarThatCreatesAGap_doesNotTouchIt() {
        next(108, 110, 100, 101);
        next(101, 101, 92, 93);

        assertThat(next(93, 96, 88, 89)).isEmpty();   // creates [96, 100]
    }

    @Test
    void bullishGaps_areIgnored() {
        next(80, 82, 79, 81);
        next(81, 90, 81, 89);
        next(89, 95, 85, 94);   // bullish gap [82, 85]

        assertThat(next(94, 96, 80, 82)).isEmpty();
    }
}
