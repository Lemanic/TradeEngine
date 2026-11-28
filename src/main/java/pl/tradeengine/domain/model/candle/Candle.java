package pl.tradeengine.domain.model.candle;

import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;

import java.math.BigDecimal;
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
}
