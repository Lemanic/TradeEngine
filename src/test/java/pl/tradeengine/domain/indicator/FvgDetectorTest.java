package pl.tradeengine.domain.indicator;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.FvgKind;
import pl.tradeengine.domain.model.FvgStatus;
import pl.tradeengine.domain.model.FvgZone;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** Regula ze skryptu "Fair Value Gap [LuxLemaneiro]" z progiem 0%. */
class FvgDetectorTest {

    private static final Symbol BTC = new Symbol("BTCUSD");
    private static final ZonedDateTime T = ZonedDateTime.parse("2026-11-28T10:00:00Z");

    private static PriceCandle candle(int i, String o, String h, String l, String c) {
        return new PriceCandle(BTC, Timeframe.H1, T.plusHours(i), T.plusHours(i + 1), new BigDecimal(o),
                new BigDecimal(h), new BigDecimal(l), new BigDecimal(c));
    }

    private static Optional<FvgZone> third(PriceCandle a, PriceCandle b, PriceCandle c) {
        FvgDetector detector = new FvgDetector();
        assertThat(detector.detect(a)).isEmpty();
        assertThat(detector.detect(b)).isEmpty();
        return detector.detect(c);
    }

    @Test
    void aBullishGapIsTheSpaceBetweenTheFirstHighAndTheThirdLow() {
        Optional<FvgZone> zone = third(
                candle(0, "100", "105", "99", "104"),
                candle(1, "104", "112", "103", "111"),   // zamyka sie nad 105
                candle(2, "111", "115", "107", "114"));  // low 107 > high[2] 105

        assertThat(zone).hasValueSatisfying(z -> {
            assertThat(z.getDirection()).isEqualTo(Direction.LONG);
            assertThat(z.getLowerPrice()).isEqualByComparingTo("105");
            assertThat(z.getUpperPrice()).isEqualByComparingTo("107");
            assertThat(z.getKind()).isEqualTo(FvgKind.FVG);
            assertThat(z.getStatus()).isEqualTo(FvgStatus.CREATED);
            assertThat(z.getTimeframe()).isEqualTo(Timeframe.H1);
            assertThat(z.getSymbol()).isEqualTo(BTC);
        });
    }

    @Test
    void aBearishGapIsTheSpaceBetweenTheThirdHighAndTheFirstLow() {
        Optional<FvgZone> zone = third(
                candle(0, "110", "111", "105", "106"),
                candle(1, "106", "107", "98", "99"),     // zamyka sie pod 105
                candle(2, "99", "103", "96", "97"));     // high 103 < low[2] 105

        assertThat(zone).hasValueSatisfying(z -> {
            assertThat(z.getDirection()).isEqualTo(Direction.SHORT);
            assertThat(z.getLowerPrice()).isEqualByComparingTo("103");
            assertThat(z.getUpperPrice()).isEqualByComparingTo("105");
        });
    }

    @Test
    void theMiddleCandleMustCloseBeyondTheFirstCandlesEdge_closeOneCondition() {
        // Luka jest (107 > 105), ale srodkowa swieca zamyka sie POD 105 — skrypt LuxAlgo jej nie zglasza.
        assertThat(third(
                candle(0, "100", "105", "99", "104"),
                candle(1, "104", "112", "103", "104.5"),
                candle(2, "111", "115", "107", "114"))).isEmpty();

        assertThat(third(
                candle(0, "110", "111", "105", "106"),
                candle(1, "106", "107", "98", "105.5"),
                candle(2, "99", "103", "96", "97"))).isEmpty();
    }

    @Test
    void touchingIsNotAGap_theGapMustBeStrictlyPositive() {
        // (low - high[2]) / high[2] > 0: low rowne high[2] to zero, nie luka
        assertThat(third(
                candle(0, "100", "105", "99", "104"),
                candle(1, "104", "112", "103", "111"),
                candle(2, "111", "115", "105", "114"))).isEmpty();
    }

    @Test
    void slidesOverTheLastThreeCandles() {
        FvgDetector detector = new FvgDetector();
        detector.detect(candle(0, "100", "101", "99", "100"));
        detector.detect(candle(1, "100", "105", "99", "104"));
        detector.detect(candle(2, "104", "112", "103", "111"));

        // swiece 1, 2, 3: luka 105..107
        assertThat(detector.detect(candle(3, "111", "115", "107", "114"))).isPresent();
        // swiece 2, 3, 4: high[2] = 112, low = 113 -> nowa luka 112..113 (srodkowa zamyka sie 114 > 112)
        assertThat(detector.detect(candle(4, "114", "118", "113", "117")))
                .hasValueSatisfying(z -> assertThat(z.getLowerPrice()).isEqualByComparingTo("112"));
    }
}
