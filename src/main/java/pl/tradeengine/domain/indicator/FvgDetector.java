package pl.tradeengine.domain.indicator;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.FvgKind;
import pl.tradeengine.domain.model.FvgStatus;
import pl.tradeengine.domain.model.FvgZone;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.Optional;

/**
 * Fair Value Gap ze skryptu „Fair Value Gap [LuxLemaneiro]” (LuxAlgo z alertem JSON) — tak, jak
 * wysyłał alerty {@code /fvg}, z wejściami domyślnymi (próg 0%):
 * <pre>
 * bull_fvg = low > high[2] and close[1] > high[2] and (low - high[2]) / high[2] > 0   // strefa [high[2], low]
 * bear_fvg = high < low[2] and close[1] < low[2] and (low[2] - high) / high > 0       // strefa [high, low[2]]
 * </pre>
 * Warunek {@code close[1]} (świeca środkowa zamyka się za krawędzią pierwszej) doszedł 2026-11-28;
 * wcześniej tu go nie było. Na 90 dniach historii zmienia ~0,5% stref — przy prawdziwej luce świeca
 * środkowa i tak prawie zawsze się tam zamyka — ale bez niego to nie byłby ten sam wskaźnik.
 *
 * <p>Jeden obiekt na rynek i interwał; nie jest bezpieczny wątkowo.
 */
@Slf4j
public class FvgDetector {

    private final Deque<PriceCandle> buffer = new LinkedList<>();

    public Optional<FvgZone> detect(PriceCandle currentCandle) {
        buffer.addLast(currentCandle);

        if (buffer.size() > 3) {
            buffer.removeFirst();
        }

        if (buffer.size() < 3) {
            return Optional.empty();
        }

        Iterator<PriceCandle> it = buffer.iterator();
        PriceCandle c2 = it.next(); // -2
        PriceCandle c1 = it.next(); // -1
        PriceCandle c0 = it.next(); // current

        Symbol symbol = currentCandle.symbol();
        Timeframe timeframe = currentCandle.timeframe();

        if (c2.high().compareTo(c0.low()) < 0 && c1.close().compareTo(c2.high()) > 0) {
            log.debug("Detected Bullish FVG on {} {} at {}: [{} - {}]",
                    symbol.code(), timeframe, c0.closeTime(), c2.high(), c0.low());

            return Optional.of(new FvgZone(
                    null, symbol, timeframe, Direction.LONG,
                    c2.high(), c0.low(), null, FvgKind.FVG, FvgStatus.CREATED
            ));
        }

        if (c2.low().compareTo(c0.high()) > 0 && c1.close().compareTo(c2.low()) < 0) {
            log.debug("Detected Bearish FVG on {} {} at {}: [{} - {}]",
                    symbol.code(), timeframe, c0.closeTime(), c0.high(), c2.low());

            return Optional.of(new FvgZone(
                    null, symbol, timeframe, Direction.SHORT,
                    c0.high(), c2.low(), null, FvgKind.FVG, FvgStatus.CREATED
            ));
        }

        return Optional.empty();
    }
}
