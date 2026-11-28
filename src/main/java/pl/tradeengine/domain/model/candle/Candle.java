package pl.tradeengine.domain.model.candle;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.Objects;

/**
 * Zamknięta świeca jednego rynku na jednym interwale — w tej postaci trafia do bazy i do
 * składania wyższych interwałów.
 *
 * <p>{@code symbol} to nazwa w aplikacji (ta, pod którą wyciszenia i historia sygnałów są
 * zapisane), nie identyfikator rynku u dostawcy — tłumaczenie robi adapter źródła. Ceny są już po
 * przeliczeniu na jedną sztukę tokena: {@code kPEPE} z Hyperliquid jest wyceniane za 1000 sztuk.
 */
public record Candle(
        Symbol symbol,
        Timeframe timeframe,
        Instant openTime,
        BigDecimal open,
        BigDecimal high,
        BigDecimal low,
        BigDecimal close,
        BigDecimal volume
) {

    public Candle {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(timeframe, "timeframe");
        Objects.requireNonNull(openTime, "openTime");
        Objects.requireNonNull(open, "open");
        Objects.requireNonNull(high, "high");
        Objects.requireNonNull(low, "low");
        Objects.requireNonNull(close, "close");
        Objects.requireNonNull(volume, "volume");
    }

    /**
     * Koniec świecy, wyłącznie: świeca H1 otwarta o 10:00 zamyka się o 11:00, a następna otwiera
     * się w tej samej chwili. Hyperliquid podaje w {@code T} milisekundę wcześniej (10:59:59.999).
     */
    public Instant closeTime() {
        return openTime.plus(timeframe.getDuration());
    }

    /**
     * {@code (high + low + close) / 3} z 16 cyframi znaczącymi — wejście WaveTrend. <b>Nie</b>
     * {@code PriceCandleUtils.hlc3}: ten obcina do 8 miejsc po przecinku, a PEPE za sztukę kosztuje
     * ~0.000004, więc zostałyby 3 cyfry, a WaveTrend liczy różnice ceny od średniej.
     */
    public BigDecimal hlc3() {
        return high.add(low).add(close).divide(THREE, MathContext.DECIMAL64);
    }

    private static final BigDecimal THREE = BigDecimal.valueOf(3);
}
