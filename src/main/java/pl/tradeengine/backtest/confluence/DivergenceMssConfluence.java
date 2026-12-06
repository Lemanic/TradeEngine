package pl.tradeengine.backtest.confluence;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Pairs a divergence with two market structure shifts — one on each of two timeframes — that happened
 * within {@code window} of it, before or after, in any order. The alert fires at the moment the last of
 * the three arrives, so it uses only what was known then.
 *
 * <p>Every time is the close of the bar that confirmed the event, and the window is measured from the
 * divergence: an MSS {@code window} before it and one {@code window} after it both count, but two MSS
 * that are each close to a different divergence do not pair with each other.
 *
 * <p>Each divergence fires at most once. When one event completes several divergences at once, the
 * newest of them fires and the others are spent with it, so one moment gives one alert. An MSS can
 * still complete a later divergence: a structure shift is a state the market stays in, not a one-off.
 *
 * <p>Feed events in time order; one instance per market and direction.
 */
public class DivergenceMssConfluence {

    /** A divergence, confirmed at the close of its bar; {@code low} is that bar's extreme, for drawing. */
    public record Divergence(ZonedDateTime time, double low) {
    }

    /** An MSS on its bar's close; {@code level} is the broken protected level, set at {@code levelTime}. */
    public record Mss(ZonedDateTime time, double level, ZonedDateTime levelTime) {
    }

    public record Alert(ZonedDateTime time, Divergence divergence, Mss lowerTf, Mss higherTf) {
    }

    private final Duration window;
    private final List<Divergence> divergences = new ArrayList<>();
    private final List<Divergence> spent = new ArrayList<>();
    private final List<Mss> lowerTf = new ArrayList<>();
    private final List<Mss> higherTf = new ArrayList<>();

    public DivergenceMssConfluence(Duration window) {
        this.window = window;
    }

    public Optional<Alert> onDivergence(Divergence divergence) {
        divergences.add(divergence);
        return check(divergence.time());
    }

    public Optional<Alert> onLowerTfMss(Mss mss) {
        lowerTf.add(mss);
        return check(mss.time());
    }

    public Optional<Alert> onHigherTfMss(Mss mss) {
        higherTf.add(mss);
        return check(mss.time());
    }

    private Optional<Alert> check(ZonedDateTime now) {
        // Nothing older than two windows can still pair: an MSS must sit within one window of a
        // divergence that is itself at most one window old.
        ZonedDateTime horizon = now.minus(window.multipliedBy(2));
        divergences.removeIf(d -> d.time().isBefore(horizon));
        spent.removeIf(d -> d.time().isBefore(horizon));
        lowerTf.removeIf(m -> m.time().isBefore(horizon));
        higherTf.removeIf(m -> m.time().isBefore(horizon));

        List<Divergence> complete = new ArrayList<>();
        Alert alert = null;
        for (Divergence d : divergences.reversed()) {
            if (spent.contains(d) || d.time().isBefore(now.minus(window))) {
                continue;
            }
            Optional<Mss> low = nearest(lowerTf, d.time());
            Optional<Mss> high = nearest(higherTf, d.time());
            if (low.isPresent() && high.isPresent()) {
                complete.add(d);
                if (alert == null) {
                    alert = new Alert(now, d, low.get(), high.get());
                }
            }
        }
        spent.addAll(complete);
        return Optional.ofNullable(alert);
    }

    private Optional<Mss> nearest(List<Mss> events, ZonedDateTime at) {
        return events.stream()
                .filter(m -> !Duration.between(at, m.time()).abs().minus(window).isPositive())
                .min(Comparator.comparing(m -> Duration.between(at, m.time()).abs()));
    }
}
