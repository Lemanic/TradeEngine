package pl.tradeengine.domain.accumulation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * One signal of the accumulation dry run as history: what the rule said, what the virtual account did with it, and
 * the account after it. A skipped one (cap full, nothing above the core) is kept too, with its reason and no amounts.
 *
 * @param id        {@code null} until stored
 * @param price     the real price of the signal (for a sale, already back from the mirrored rule)
 * @param btc       BTC bought or sold; zero when skipped
 * @param usd       dollars spent or received; zero when skipped
 */
public record AccumulationTrade(Long id, String symbol, String variant, Side side, Instant signalTime, int cycle, int number,
                                BigDecimal price, boolean executed, String skipReason, BigDecimal btc, BigDecimal usd,
                                double contextWt1, double windowWt1, double entryWt1, BigDecimal equityAfter,
                                BigDecimal cashAfter, BigDecimal btcAfter, BigDecimal coreBtcAfter, double exposureAfter,
                                Instant recordedAt) {

    public enum Side { BUY, SELL }

    public AccumulationTrade {
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(variant, "variant");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(signalTime, "signalTime");
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(btc, "btc");
        Objects.requireNonNull(usd, "usd");
        Objects.requireNonNull(recordedAt, "recordedAt");
        if (!executed && skipReason == null) {
            throw new IllegalArgumentException("a skipped signal needs its reason");
        }
    }

    public AccumulationTrade withId(Long newId) {
        return new AccumulationTrade(newId, symbol, variant, side, signalTime, cycle, number, price, executed, skipReason, btc, usd,
                contextWt1, windowWt1, entryWt1, equityAfter, cashAfter, btcAfter, coreBtcAfter, exposureAfter, recordedAt);
    }
}
