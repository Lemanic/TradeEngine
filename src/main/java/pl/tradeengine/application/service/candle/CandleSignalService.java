package pl.tradeengine.application.service.candle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.application.service.WebhookProcessingService;
import pl.tradeengine.domain.indicator.FvgDetector;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.indicator.WaveTrendIndicator.WaveTrendResult;
import pl.tradeengine.domain.model.FvgZone;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.SignalSource;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Momentum, cena i strefy FVG liczone ze świec Hyperliquid — zamiast webhooków {@code /momentum},
 * {@code /price} i {@code /fvg}, po przełączeniu {@code market-data.signals.momentum-price-fvg: HL}.
 *
 * <p>Wszystko idzie tymi samymi drzwiami co webhook ({@code WebhookProcessingService.record*}),
 * więc cykl życia stref, Grinder i wyciszenia działają tym samym kodem; różni się źródło
 * ({@code HL ·}) i to, że ze świec znamy cenę i czas zamknięcia.
 *
 * <ul>
 *     <li><b>cena</b> — każda zamknięta M5 (high/low/close), jak alert {@code /price}; czas
 *     zdarzeń w strefach to zamknięcie świecy;</li>
 *     <li><b>FVG</b> — „Fair Value Gap [LuxLemaneiro]” ({@link FvgDetector}) na H1, H4, D1;
 *     W1 tylko przy {@code w1Fvg} — z TradingView strefy W1 nigdy nie docierały;</li>
 *     <li><b>momentum</b> — przecięcie wt1/wt2 Cipher B na H1, H4 (szczyt/dołek z ceną zamknięcia
 *     świecy, z TV było 0) i D1, W1 (bias). Potwierdzone na 90 dniach {@code swing_point}: 98%.</li>
 * </ul>
 *
 * <p>Na świecy najpierw FVG, potem momentum — kolejność nieistotna dla strategii, ale stała, żeby
 * testy i logi były powtarzalne. Rozgrzewka buduje stan bez żadnego sygnału.
 *
 * <p>Nie jest bezpieczna wątkowo: wywołuje ją wątek zbierania świec.
 */
public class CandleSignalService implements ClosedCandleListener {

    private static final Logger log = LoggerFactory.getLogger(CandleSignalService.class);

    public static final Set<Timeframe> MOMENTUM_TIMEFRAMES = EnumSet.of(Timeframe.H1, Timeframe.H4, Timeframe.D1,
            Timeframe.W1);

    private final WebhookProcessingService signals;
    private final Set<Timeframe> fvgTimeframes;
    private final Map<String, State> states = new HashMap<>();

    public CandleSignalService(WebhookProcessingService signals, boolean w1Fvg) {
        this.signals = signals;
        this.fvgTimeframes = w1Fvg
                ? EnumSet.of(Timeframe.H1, Timeframe.H4, Timeframe.D1, Timeframe.W1)
                : EnumSet.of(Timeframe.H1, Timeframe.H4, Timeframe.D1);
    }

    public Set<Timeframe> fvgTimeframes() {
        return Set.copyOf(fvgTimeframes);
    }

    private static final class State {
        private final WaveTrendIndicator waveTrend = new WaveTrendIndicator(9, 12, 3);
        private final FvgDetector fvg = new FvgDetector();
        private java.time.Instant lastOpen;
    }

    private static String key(Symbol symbol, Timeframe timeframe) {
        return symbol.code() + "|" + timeframe;
    }

    private boolean tracked(Timeframe tf) {
        return MOMENTUM_TIMEFRAMES.contains(tf) || fvgTimeframes.contains(tf);
    }

    @Override
    public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
        if (!tracked(timeframe)) {
            return;
        }
        State state = new State();
        for (Candle candle : history) {
            advance(state, candle);
        }
        states.put(key(symbol, timeframe), state);
    }

    @Override
    public void onClosed(Candle candle) {
        if (candle.timeframe() == Timeframe.M5) {
            signals.recordPriceUpdate(asPriceCandle(candle), closeOf(candle), SignalSource.HL);
            return;
        }
        if (!tracked(candle.timeframe())) {
            return;
        }
        State state = states.computeIfAbsent(key(candle.symbol(), candle.timeframe()), k -> {
            log.warn("Sygnaly {} {} bez rozgrzewki — pierwsze swiece nie sa wiarygodne",
                    candle.symbol().code(), candle.timeframe());
            return new State();
        });
        Step step = advance(state, candle);
        if (step == null) {
            return;
        }
        if (fvgTimeframes.contains(candle.timeframe())) {
            step.fvg().ifPresent(zone -> signals.recordFvg(zone, SignalSource.HL));
        }
        if (MOMENTUM_TIMEFRAMES.contains(candle.timeframe()) && step.waveTrend().cross()) {
            signals.recordMomentum(candle.symbol(), candle.timeframe(),
                    step.waveTrend().crossUp() ? "BULLISH" : "BEARISH", candle.close(), closeOf(candle),
                    SignalSource.HL);
        }
    }

    /** Wynik jednej świecy: stan WaveTrend i strefa FVG, jeśli powstała. */
    private record Step(WaveTrendResult waveTrend, Optional<FvgZone> fvg) {
    }

    /** Dokłada świecę do stanu; {@code null}, gdy świeca nie jest późniejsza niż ostatnia. */
    private static Step advance(State state, Candle candle) {
        if (state.lastOpen != null && !candle.openTime().isAfter(state.lastOpen)) {
            return null;
        }
        state.lastOpen = candle.openTime();
        WaveTrendResult wt = state.waveTrend.next(candle.hlc3());
        Optional<FvgZone> zone = state.fvg.detect(asPriceCandle(candle));
        return new Step(wt, zone);
    }

    private static ZonedDateTime closeOf(Candle candle) {
        return candle.closeTime().atZone(ZoneOffset.UTC);
    }

    private static PriceCandle asPriceCandle(Candle candle) {
        return new PriceCandle(candle.symbol(), candle.timeframe(), candle.openTime().atZone(ZoneOffset.UTC),
                candle.closeTime().atZone(ZoneOffset.UTC), candle.open(), candle.high(), candle.low(), candle.close());
    }
}
