package pl.tradeengine.application.service.candle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.indicator.WaveTrendIndicator;
import pl.tradeengine.domain.indicator.WavetrendDivergenceDetector;
import pl.tradeengine.domain.indicator.WavetrendDivergenceDetector.Divergence;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;
import pl.tradeengine.domain.model.candle.ShadowDivergence;
import pl.tradeengine.domain.port.candle.ClosedCandleListener;
import pl.tradeengine.domain.port.candle.ShadowDivergenceRepository;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Dywergencje Wavetrend DZ liczone na zamkniętych świecach Hyperliquid — etap 3, tryb cienia.
 * Zapisuje każdą do {@code shadow_divergence}; jeśli są włączone, oddaje ją
 * {@link ShadowDivergenceAlerts}. Ze strategią TV nie ma nic wspólnego.
 *
 * <p>Stan to jeden WaveTrend i jeden detektor na rynek i interwał. Rozgrzewka ({@link #warmUp})
 * przepuszcza historię bez zapisu i bez alertów, więc restart niczego nie powtarza.
 *
 * <p>Nie jest bezpieczna wątkowo: wywołuje ją wątek zbierania świec.
 */
public class ShadowDivergenceService implements ClosedCandleListener {

    private static final Logger log = LoggerFactory.getLogger(ShadowDivergenceService.class);

    /** Interwały strategii podwójnej dywergencji; M5 służy tylko do ceny. */
    public static final Set<Timeframe> TIMEFRAMES = EnumSet.of(Timeframe.M15, Timeframe.M30, Timeframe.H1,
            Timeframe.H2, Timeframe.H4, Timeframe.H8, Timeframe.H12, Timeframe.D1, Timeframe.D2, Timeframe.D3,
            Timeframe.W1);

    private final ShadowDivergenceRepository repository;
    private final ShadowDivergenceAlerts alerts;
    private final Clock clock;
    private final Map<String, State> states = new HashMap<>();

    /** {@code alerts} może być {@code null} — wtedy tylko zapis, bez wysyłki. */
    public ShadowDivergenceService(ShadowDivergenceRepository repository, ShadowDivergenceAlerts alerts, Clock clock) {
        this.repository = repository;
        this.alerts = alerts;
        this.clock = clock;
    }

    private static final class State {
        private final WaveTrendIndicator waveTrend = new WaveTrendIndicator(9, 12, 3);
        private final WavetrendDivergenceDetector detector = new WavetrendDivergenceDetector();
        private Instant lastOpen;
        private Instant previousOpen;

        /** Dokłada świecę; zwraca dywergencję albo pustkę. Świecę nie późniejszą niż ostatnia pomija. */
        private Optional<Divergence> add(Candle candle) {
            if (lastOpen != null && !candle.openTime().isAfter(lastOpen)) {
                return Optional.empty();
            }
            previousOpen = lastOpen;
            lastOpen = candle.openTime();
            double wt1 = waveTrend.next(hlc3(candle)).wt1();
            return detector.next(wt1, candle.high().doubleValue(), candle.low().doubleValue());
        }
    }

    private static String key(Symbol symbol, Timeframe timeframe) {
        return symbol.code() + "|" + timeframe;
    }

    @Override
    public void warmUp(Symbol symbol, Timeframe timeframe, List<Candle> history) {
        if (!TIMEFRAMES.contains(timeframe)) {
            return;
        }
        State state = new State();
        history.forEach(state::add);
        states.put(key(symbol, timeframe), state);
    }

    @Override
    public void onClosed(Candle candle) {
        if (!TIMEFRAMES.contains(candle.timeframe())) {
            return;
        }
        State state = states.computeIfAbsent(key(candle.symbol(), candle.timeframe()), k -> {
            log.warn("Dywergencje {} {} bez rozgrzewki — pierwsze swiece nie sa wiarygodne",
                    candle.symbol().code(), candle.timeframe());
            return new State();
        });
        Optional<Divergence> divergence = state.add(candle);
        if (divergence.isEmpty()) {
            return;
        }
        Divergence d = divergence.get();
        // Piwot to świeca poprzednia; przy ciągłych świecach to otwarcie bieżącej minus interwał.
        Instant pivotOpen = state.previousOpen != null
                ? state.previousOpen
                : candle.openTime().minus(candle.timeframe().getDuration());
        ShadowDivergence saved = repository.save(new ShadowDivergence(null, candle.symbol(), candle.timeframe(),
                d.direction(), candle.closeTime(), pivotOpen, d.oscPivot(), d.oscPrevious(), d.pricePivot(),
                d.pricePrevious(), clock.instant()));
        log.info("Dywergencja HL {} {} {} (wt1 {} vs {})", saved.symbol().code(), saved.timeframe(),
                saved.direction(), Math.round(d.oscPivot()), Math.round(d.oscPrevious()));
        if (alerts != null) {
            alerts.onDivergence(saved);
        }
    }

    /**
     * {@code (high + low + close) / 3} z 16 cyframi znaczącymi — <b>nie</b>
     * {@code PriceCandleUtils.hlc3}, który obcina do 8 miejsc po przecinku: PEPE za sztukę kosztuje
     * ~0.000004, więc zostałyby 3 cyfry, a WaveTrend liczy różnice ceny od średniej.
     */
    static BigDecimal hlc3(Candle candle) {
        return candle.high().add(candle.low()).add(candle.close()).divide(THREE, MathContext.DECIMAL64);
    }

    private static final BigDecimal THREE = BigDecimal.valueOf(3);
}
