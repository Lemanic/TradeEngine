package pl.tradeengine.application.service.accumulation;

import pl.tradeengine.domain.model.Timeframe;

import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A timeframe of the dry run's rule. Either one the candle collection delivers ({@link Timeframe}), or one the dry run
 * builds itself from M5 — e.g. M10, which Hyperliquid does not serve and the application does not collect. Building it
 * here keeps the collection of the 43 markets untouched (docs/momentum-accumulation-research.md 3.15: the H8 &gt; M10
 * &gt; M5 pair). Named like the timeframes: {@code M10}, {@code H8}.
 */
public record DryRunInterval(String name, Duration duration) {

    private static final Pattern NAME = Pattern.compile("([MHD])(\\d+)");

    public DryRunInterval {
        Objects.requireNonNull(name, "name");
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("a positive duration is needed: " + name);
        }
    }

    public static DryRunInterval of(Timeframe timeframe) {
        return new DryRunInterval(timeframe.name(), timeframe.getDuration());
    }

    /** {@code H8} or {@code M10}: a timeframe if the application has one, otherwise minutes, hours or days. */
    public static DryRunInterval parse(String name) {
        Optional<Timeframe> tf = Arrays.stream(Timeframe.values()).filter(t -> t.name().equals(name)).findFirst();
        if (tf.isPresent()) {
            return of(tf.get());
        }
        Matcher m = NAME.matcher(name == null ? "" : name);
        if (!m.matches() || Integer.parseInt(m.group(2)) <= 0) {
            throw new IllegalArgumentException("unknown interval: " + name + " (expected e.g. M10, H8, D1)");
        }
        long n = Long.parseLong(m.group(2));
        Duration d = switch (m.group(1)) {
            case "M" -> Duration.ofMinutes(n);
            case "H" -> Duration.ofHours(n);
            default -> Duration.ofDays(n);
        };
        return new DryRunInterval(name, d);
    }

    /** The collected timeframe this is, if any. */
    public Optional<Timeframe> timeframe() {
        return Arrays.stream(Timeframe.values()).filter(t -> t.name().equals(name)).findFirst();
    }

    /** Built by the dry run from M5 candles. */
    public boolean derived() {
        return timeframe().isEmpty();
    }

    @Override
    public String toString() {
        return name;
    }
}
