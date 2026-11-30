package pl.tradeengine.domain.indicator;

import pl.tradeengine.domain.model.Direction;

import java.util.Optional;

/**
 * Regularne dywergencje ze skryptu „Wavetrend in Dynamic Zones with Kumo Implied Volatility” —
 * algorytm, z którego szły alerty {@code /divergence} na TradingView.
 *
 * <p>Potwierdzone 2026-11-28 na eksporcie {@code divergence_signal} z produ: na wykresach, które na
 * TV pochodzą z Hyperliquid (te same dane), ten algorytm odtwarza 80 z 80 alertów co do świecy;
 * Cipher B ({@code backtest/indicators/WtDivergenceDetector}) — 15%
 * ({@code docs/tradingview-to-hyperliquid.md}, „Porównanie z historycznymi alertami TV”).
 *
 * <p>Port 1:1 fragmentu Pine z wejściami domyślnymi:
 * <pre>
 * osc     = tsi1                                   // wt1 = ema(ci, 12)
 * plFound = not na(ta.pivotlow(osc, lbL = 5, lbR = 1))
 * oscHL   = osc[1] > ta.valuewhen(plFound, osc[1], 1) and _inRange(plFound[1])   // 2..100
 * priceLL = low[1] < ta.valuewhen(plFound, low[1], 1)
 * bullCond = priceLL and oscHL and plFound           // niedźwiedzia symetrycznie na szczytach
 * </pre>
 * Bez progów wykupienia/wyprzedania i bez dywergencji ukrytych ({@code plotHidden* = false}).
 *
 * <p>Piwot jest świecą <b>poprzednią</b> ({@code lbR = 1}), więc dywergencja potwierdza się na
 * świecy po nim — {@link #next} zgłasza ją na tej świecy, na której TradingView wysyłał alert
 * ({@code once per bar close}). Piwot wymaga ściśle niższej (wyższej) wartości niż 5 świec przed
 * i 1 po — przy wartościach {@code double} remisy się nie zdarzają.
 *
 * <p>Jeden obiekt na rynek i interwał; nie jest bezpieczny wątkowo.
 */
public class WavetrendDivergenceDetector {

    static final int LEFT = 5;
    static final int RIGHT = 1;
    static final int MIN_BARS_BETWEEN = 2;
    static final int MAX_BARS_BETWEEN = 100;

    private static final int WINDOW = LEFT + RIGHT + 1;

    // Ostatnie WINDOW świec; indeks 0 = najstarsza.
    private final double[] osc = new double[WINDOW];
    private final double[] highs = new double[WINDOW];
    private final double[] lows = new double[WINDOW];
    private long bar = -1;

    private Pivot lastLow;
    private Pivot lastHigh;

    /** Piwot: na której świecy go potwierdzono i jakie miał wartości. */
    private record Pivot(long confirmedAt, double osc, double price) {
    }

    /**
     * Dywergencja potwierdzona na bieżącej świecy. Piwot to świeca poprzednia
     * ({@link #PIVOT_OFFSET} wstecz), poprzedni piwot — {@code barsBetween + 1} świec przed nim.
     */
    public record Divergence(Direction direction, double oscPivot, double oscPrevious,
                             double pricePivot, double pricePrevious, int barsBetween) {
    }

    /** O ile świec przed świecą potwierdzenia leży piwot. */
    public static final int PIVOT_OFFSET = RIGHT;

    /** Dokłada zamkniętą świecę: wt1 i jej high/low. Zwraca dywergencję potwierdzoną na niej. */
    public Optional<Divergence> next(double wt1, double high, double low) {
        shift(osc, wt1);
        shift(highs, high);
        shift(lows, low);
        bar++;
        if (bar < WINDOW - 1) {
            return Optional.empty();
        }

        int p = WINDOW - 1 - RIGHT;
        double pivot = osc[p];
        boolean pivotLow = true;
        boolean pivotHigh = true;
        for (int k = 0; k < WINDOW; k++) {
            if (k == p) {
                continue;
            }
            pivotLow &= pivot < osc[k];
            pivotHigh &= pivot > osc[k];
        }

        Divergence result = null;
        if (pivotLow) {
            Pivot previous = lastLow;
            if (previous != null && inRange(previous) && pivot > previous.osc() && lows[p] < previous.price()) {
                result = new Divergence(Direction.LONG, pivot, previous.osc(), lows[p], previous.price(),
                        (int) (bar - previous.confirmedAt() - 1));
            }
            lastLow = new Pivot(bar, pivot, lows[p]);
        }
        if (pivotHigh) {
            Pivot previous = lastHigh;
            if (previous != null && inRange(previous) && pivot < previous.osc() && highs[p] > previous.price()) {
                result = new Divergence(Direction.SHORT, pivot, previous.osc(), highs[p], previous.price(),
                        (int) (bar - previous.confirmedAt() - 1));
            }
            lastHigh = new Pivot(bar, pivot, highs[p]);
        }
        return Optional.ofNullable(result);
    }

    /** {@code _inRange(plFound[1])}: {@code ta.barssince} liczony od świecy po poprzednim potwierdzeniu. */
    private boolean inRange(Pivot previous) {
        long bars = bar - previous.confirmedAt() - 1;
        return bars >= MIN_BARS_BETWEEN && bars <= MAX_BARS_BETWEEN;
    }

    private static void shift(double[] window, double value) {
        System.arraycopy(window, 1, window, 0, window.length - 1);
        window[window.length - 1] = value;
    }
}
