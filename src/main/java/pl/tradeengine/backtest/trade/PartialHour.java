package pl.tradeengine.backtest.trade;

import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.Timeframe;

import java.util.ArrayList;
import java.util.List;

/**
 * The H1 bar in progress, built from the M15 bars since the last H1 close, so that a long planned in
 * the middle of an hour sees that hour's low and its close so far — and nothing later. Empty right after
 * an H1 close.
 */
public class PartialHour {

    private final int history;
    private PriceCandle partial;

    /** @param history how many closed H1 bars {@link #view} keeps before the hour in progress */
    public PartialHour(int history) {
        this.history = history;
    }

    /** A closed M15 bar. */
    public void add(PriceCandle m15) {
        partial = partial == null
                ? new PriceCandle(m15.symbol(), Timeframe.H1, m15.openTime(), m15.closeTime(),
                m15.open(), m15.high(), m15.low(), m15.close())
                : new PriceCandle(partial.symbol(), Timeframe.H1, partial.openTime(), m15.closeTime(), partial.open(),
                partial.high().max(m15.high()), partial.low().min(m15.low()), m15.close());
    }

    /** An H1 bar closed: the hour in progress is that bar now. */
    public void reset() {
        partial = null;
    }

    /** The last {@code history} of the first {@code closed} H1 bars, plus the hour in progress if there is one. */
    public List<PriceCandle> view(List<PriceCandle> h1, int closed) {
        List<PriceCandle> view = new ArrayList<>(h1.subList(Math.max(0, closed - history), closed));
        if (partial != null) {
            view.add(partial);
        }
        return view;
    }
}
