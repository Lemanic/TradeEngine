package pl.tradeengine.backtest.confluence;

import pl.tradeengine.backtest.indicators.FvgDetector;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.FvgZone;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Timeframe;

import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Reports when price reaches the extreme bearish FVG of a move down on one timeframe.
 *
 * <p>The extreme FVG is the lowest one of the move — the one closest to its low, which a bounce reaches
 * first. On the way down every new bearish FVG lies below the previous ones, so the newest open one is
 * that zone: each new bearish FVG takes over, and the ones above it stop counting. Reaching it means a
 * wick up to its {@code lower} edge. After that nothing is armed until the next bearish FVG forms, so a
 * bounce that goes on through the higher zones reports nothing more.
 *
 * <p>Feed closed candles in order; one instance per market and timeframe.
 */
public class ExtremeFvgTouchTracker {

    /**
     * The extreme FVG reached on the bar closing at {@code time}.
     *
     * @param start the open of the zone's first candle, where the move that left it began
     */
    public record Touch(Timeframe timeframe, ZonedDateTime time, double lower, double upper, ZonedDateTime start) {
    }

    private final FvgDetector detector = new FvgDetector();
    private Touch armed;

    public Optional<Touch> onCandle(PriceCandle candle) {
        Optional<Touch> touch = Optional.empty();
        if (armed != null && candle.high().doubleValue() >= armed.lower()) {
            touch = Optional.of(new Touch(armed.timeframe(), candle.closeTime(), armed.lower(), armed.upper(), armed.start()));
            armed = null;
        }
        // A zone forms on its third candle's close, so the candle that makes it cannot also reach it.
        Optional<FvgZone> zone = detector.detect(candle);
        if (zone.isPresent() && zone.get().getDirection() == Direction.SHORT) {
            ZonedDateTime start = candle.openTime().minus(candle.timeframe().getDuration().multipliedBy(2));
            armed = new Touch(candle.timeframe(), null, zone.get().getLowerPrice().doubleValue(),
                    zone.get().getUpperPrice().doubleValue(), start);
        }
        return touch;
    }
}
