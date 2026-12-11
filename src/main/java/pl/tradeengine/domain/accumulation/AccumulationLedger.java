package pl.tradeengine.domain.accumulation;

import java.time.Instant;
import java.util.Objects;

/**
 * The virtual account of the accumulation dry run — the rules of {@code docs/momentum-accumulation-leverage-rules.txt}
 * applied to a start capital kept apart from any real account. Pure, no Spring; mutable, not thread-safe.
 *
 * <ul>
 *     <li><b>equity</b> = cash + BTC × price; cash below zero is a loan;</li>
 *     <li><b>buy</b>: {@code buyFraction} of current equity, shrunk so that the position never exceeds
 *     {@code maxExposure} × equity at the moment of buying; a full cap skips the buy;</li>
 *     <li><b>core</b>: {@code coreFraction} of all BTC ever bought, never sold;</li>
 *     <li><b>sell</b>: everything above the core; the dollars repay the loan first by simply raising cash.</li>
 * </ul>
 * No fees, no funding, no liquidation — the same simplifications as the backtest it mirrors.
 */
public final class AccumulationLedger {

    public record Settings(double startCapital, double buyFraction, double maxExposure, double coreFraction) {
        public Settings {
            if (startCapital <= 0 || buyFraction <= 0 || buyFraction > 1 || maxExposure < 1 || coreFraction < 0
                    || coreFraction > 1) {
                throw new IllegalArgumentException("invalid ledger settings");
            }
        }
    }

    /** Everything that has to survive a restart. */
    public record State(double startCapital, double cash, double btc, double bought, int buys, int sells,
                       Instant startedAt, Instant lastSignalAt) {
        public static State start(double capital, Instant at) {
            return new State(capital, capital, 0, 0, 0, 0, at, null);
        }
    }

    /** What a buy or a sale did, with the ledger after it at the same price. */
    public record Fill(boolean done, String reason, double usd, double btc, double price, Snapshot after) {}

    /** The ledger marked at a price. */
    public record Snapshot(double equity, double cash, double btc, double positionUsd, double loan, double exposure,
                           double coreBtc, double returnPct) {}

    private final Settings settings;
    private State state;

    public AccumulationLedger(Settings settings, State state) {
        this.settings = settings;
        this.state = Objects.requireNonNull(state, "state");
    }

    public Fill buy(double price, Instant at) {
        double equity = state.cash() + state.btc() * price;
        if (equity <= 0) {
            return new Fill(false, "kapitał wyczerpany", 0, 0, price, snapshot(price));
        }
        double room = settings.maxExposure() * equity - state.btc() * price;
        double usd = Math.min(settings.buyFraction() * equity, room);
        if (usd <= 1e-9) {
            return new Fill(false, String.format(java.util.Locale.ROOT, "limit %.1fx pełny", settings.maxExposure()),
                    0, 0, price, snapshot(price));
        }
        double qty = usd / price;
        state = new State(state.startCapital(), state.cash() - usd, state.btc() + qty, state.bought() + qty,
                state.buys() + 1, state.sells(), state.startedAt(), at);
        return new Fill(true, null, usd, qty, price, snapshot(price));
    }

    public Fill sell(double price, Instant at) {
        double qty = Math.max(0, state.btc() - state.bought() * settings.coreFraction());
        if (qty <= 1e-12) {
            return new Fill(false, "nic ponad core", 0, 0, price, snapshot(price));
        }
        state = new State(state.startCapital(), state.cash() + qty * price, state.btc() - qty, state.bought(),
                state.buys(), state.sells() + 1, state.startedAt(), at);
        return new Fill(true, null, qty * price, qty, price, snapshot(price));
    }

    public Snapshot snapshot(double price) {
        double position = state.btc() * price;
        double equity = state.cash() + position;
        return new Snapshot(equity, state.cash(), state.btc(), position, Math.max(0, -state.cash()),
                equity > 0 ? position / equity : Double.POSITIVE_INFINITY, state.bought() * settings.coreFraction(),
                (equity / state.startCapital() - 1) * 100);
    }

    public State state() {
        return state;
    }

    public Settings settings() {
        return settings;
    }
}
