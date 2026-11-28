package pl.tradeengine.domain.model.candle;

import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.time.Instant;
import java.util.Objects;

/**
 * Dywergencja policzona w aplikacji ze świec Hyperliquid — tryb cienia etapu 3. Żyje obok
 * {@code DivergenceSignal} z webhooków TV, nigdy zamiast: strategia TV szuka pary w
 * {@code divergence_signal}, więc dywergencja stąd w tamtej tabeli wysłałaby prawdziwy alert.
 *
 * <p>{@code candleCloseTime} — zamknięcie świecy potwierdzenia, czyli chwila, w której TradingView
 * wysyłał alert; {@code pivotOpenTime} — otwarcie świecy piwotu (poprzedniej), tam skrypt rysuje
 * znacznik. Wartości oscylatora (wt1) i ceny obu piwotów pozwalają rozebrać każdą rozbieżność z TV.
 */
public record ShadowDivergence(
        Long id,
        Symbol symbol,
        Timeframe timeframe,
        Direction direction,
        Instant candleCloseTime,
        Instant pivotOpenTime,
        double oscPivot,
        double oscPrevious,
        double pricePivot,
        double pricePrevious,
        Instant detectedAt
) {

    public ShadowDivergence {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(timeframe, "timeframe");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(candleCloseTime, "candleCloseTime");
        Objects.requireNonNull(pivotOpenTime, "pivotOpenTime");
        Objects.requireNonNull(detectedAt, "detectedAt");
    }

    public ShadowDivergence withId(Long newId) {
        return new ShadowDivergence(newId, symbol, timeframe, direction, candleCloseTime, pivotOpenTime,
                oscPivot, oscPrevious, pricePivot, pricePrevious, detectedAt);
    }
}
