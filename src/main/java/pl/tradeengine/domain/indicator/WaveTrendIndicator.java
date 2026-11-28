package pl.tradeengine.domain.indicator;

import java.math.BigDecimal;

/**
 * WaveTrend (LazyBear) liczony świeca po świecy — wspólny dla obu skryptów z TradingView, które
 * zasilają aplikację:
 * <ul>
 *     <li><b>wt1</b> = {@code ema(ci, averageLen)} — oscylator, na którym „Wavetrend in Dynamic
 *     Zones” szuka dywergencji ({@code tsi1} w Pine; patrz {@link WavetrendDivergenceDetector});</li>
 *     <li><b>wt2</b> = {@code sma(wt1, maLen)} — linia sygnałowa Cipher B; przecięcie wt1/wt2 to
 *     alert {@code MOMENTUM_WAVE}.</li>
 * </ul>
 *
 * <p>Z produkcji używany jako {@code new WaveTrendIndicator(9, 12, 3)}, tak jak w obu skryptach.
 * EMA startuje od pierwszej wartości, a {@code ta.ema} w Pine od średniej — różnica wygasa po
 * kilkudziesięciu świecach, dlatego wskaźnik trzeba rozgrzać historią, zanim się mu uwierzy.
 *
 * <p>Jeden obiekt na rynek i interwał; nie jest bezpieczny wątkowo.
 */
public class WaveTrendIndicator {

    private final EMA esaEMA;
    private final EMA deEMA;
    private final EMA wt1EMA;
    private final SMA wt2SMA;

    private Double previousWt1 = null;
    private Double previousWt2 = null;

    public WaveTrendIndicator(int channelLen, int averageLen, int maLen) {
        this.esaEMA = new EMA(channelLen);
        this.deEMA = new EMA(channelLen);
        this.wt1EMA = new EMA(averageLen);
        this.wt2SMA = new SMA(maLen);
    }

    /** Dokłada zamkniętą świecę ({@code hlc3}) i zwraca stan wskaźnika na niej. */
    public WaveTrendResult next(BigDecimal hlc3Price) {
        double src = hlc3Price.doubleValue();

        double esa = esaEMA.next(src);
        double de = deEMA.next(Math.abs(src - esa));
        double ci = (de == 0.0 || Double.isNaN(de)) ? 0.0 : (src - esa) / (0.015 * de);
        double wt1 = wt1EMA.next(ci);
        double wt2 = wt2SMA.next(wt1);

        boolean crossUp = false;
        boolean crossDown = false;
        if (previousWt1 != null && previousWt2 != null) {
            crossUp = (previousWt1 <= previousWt2) && (wt1 > wt2);
            crossDown = (previousWt1 >= previousWt2) && (wt1 < wt2);
        }

        previousWt1 = wt1;
        previousWt2 = wt2;

        return new WaveTrendResult(wt1, wt2, crossUp || crossDown, crossUp, crossDown);
    }

    public record WaveTrendResult(
            double wt1,
            double wt2,
            boolean cross,
            boolean crossUp,
            boolean crossDown
    ) {}
}
