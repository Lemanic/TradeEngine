package pl.tradeengine.domain.accumulation;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * HODL plus a leveraged overlay — the virtual account of {@code docs/momentum-accumulation-research.md} 3.29, as
 * {@code backtest/OverlayBacktest} plays it. The whole start capital buys the <b>core</b> at the start and is never sold
 * (exactly HODL). On a buy signal the account borrows {@code packetShare} × equity more, up to {@code maxLeverage} ×
 * equity of position. The loan is repaid — by selling just enough coins, the rest stays — either on a sell signal or
 * when the price touches the <b>take profit</b>: {@code takeProfitPct} above the overlay's average buy price. What the
 * overlay bought cheaper than it repaid stays as extra coins over the core.
 *
 * <p>Funding is charged on the loan (it grows the loan), per elapsed time, by the caller. Liquidation when equity at the
 * candle low falls to the maintenance margin of the whole position: the account is zero and blocked. The caller checks
 * the take profit on candles that start after the last buy, so a high earlier in the buy's own candle never closes
 * it. No fees, no slippage. Pure, no Spring; mutable, not thread-safe.
 */
public final class OverlayLedger {

    /**
     * @param packetShare   one buy borrows this share of equity (cut to the cap)
     * @param takeProfitPct the loan is repaid when the price is this % above the overlay's average buy price; 0 = never
     */
    public record Settings(double startCapital, double maxLeverage, double packetShare, double takeProfitPct,
                           double fundingApr, double maintenanceMargin, double minOrderUsd) {
        public Settings {
            if (startCapital <= 0 || maxLeverage < 1 || packetShare <= 0 || takeProfitPct < 0 || fundingApr < 0
                    || maintenanceMargin < 0 || maintenanceMargin >= 1 || minOrderUsd < 0) {
                throw new IllegalArgumentException("invalid overlay settings");
            }
        }
    }

    /**
     * Everything that has to survive a restart. {@code coreUnits}: what HODL bought at {@code startPrice} — the
     * benchmark, never sold; {@code units}: everything held (core + overlay − coins sold to repay); {@code overlayUnits}
     * and {@code overlayCost}: the overlay since the last repayment, for its average price.
     */
    public record State(double startCapital, double startPrice, double coreUnits, double units, double loan,
                        double overlayUnits, double overlayCost, int buys, int repays, int takeProfits,
                        double fundingPaid, boolean liquidated, Instant startedAt, Instant lastChangeAt) {
        public static State start(double capital, double price, Instant at) {
            if (!(price > 0)) {
                throw new IllegalArgumentException("the core needs a price");
            }
            double units = capital / price;
            return new State(capital, price, units, units, 0, 0, 0, 0, 0, 0, 0, false, at, at);
        }
    }

    /** What a buy or a repayment did, with the account after it at the same price. */
    public record Fill(boolean done, String reason, double usd, double units, double price, boolean capped, Snapshot after) {}

    /**
     * The account marked at a price. {@code netUnits}: units after repaying the loan at this price — compared with
     * {@code coreUnits}, the coins won over HODL; {@code holdEquity}: HODL's value. {@code liquidationPrice} and
     * {@code takeProfitPrice} are 0 without a loan.
     */
    public record Snapshot(double price, double equity, double units, double positionUsd, double loan, double leverage,
                           double liquidationPrice, double takeProfitPrice, double overlayAvgPrice, double coreUnits,
                           double netUnits, double holdEquity, double startCapital) {

        /** Equity against HODL's, 1 = the same. */
        public double vsHold() {
            return holdEquity > 0 ? equity / holdEquity : Double.NaN;
        }

        public double returnPct() {
            return (equity / startCapital - 1) * 100;
        }
    }

    private final Settings settings;
    private State state;

    public OverlayLedger(Settings settings, State state) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.state = Objects.requireNonNull(state, "state");
    }

    public Fill buy(double price, Instant at) {
        if (state.liquidated()) {
            return skip("konto zlikwidowane", price);
        }
        double equity = equity(price);
        if (equity <= 0) {
            return skip("kapitał wyczerpany", price);
        }
        double room = settings.maxLeverage() * equity - state.units() * price;
        double packet = settings.packetShare() * equity;
        boolean capped = packet > room;
        double usd = Math.min(packet, room);
        if (usd < settings.minOrderUsd()) {
            return skip(room < settings.minOrderUsd()
                    ? String.format(Locale.ROOT, "limit %.2fx pełny", settings.maxLeverage())
                    : String.format(Locale.ROOT, "%.2f USD poniżej minimum %.0f USD", usd, settings.minOrderUsd()), price);
        }
        double qty = usd / price;
        state = new State(state.startCapital(), state.startPrice(), state.coreUnits(), state.units() + qty,
                state.loan() + usd, state.overlayUnits() + qty, state.overlayCost() + usd, state.buys() + 1,
                state.repays(), state.takeProfits(), state.fundingPaid(), false, state.startedAt(), at);
        return new Fill(true, null, usd, qty, price, capped, snapshot(price));
    }

    /** A sell signal: the whole loan repaid at {@code price}. */
    public Fill repay(double price, Instant at) {
        if (state.liquidated()) {
            return skip("konto zlikwidowane", price);
        }
        if (state.loan() <= 1e-9) {
            return skip("brak pożyczki do spłaty", price);
        }
        return repayAt(price, at, false);
    }

    /**
     * The take profit, if the candle's {@code high} touched it: the loan repaid at the take-profit price. Call only on
     * candles that start after the last buy ({@link State#lastChangeAt()}).
     */
    public Optional<Fill> takeProfitIfReached(double high, Instant at) {
        double tp = takeProfitPrice();
        if (state.liquidated() || tp <= 0 || high < tp) {
            return Optional.empty();
        }
        return Optional.of(repayAt(tp, at, true));
    }

    /** Funding on the loan for {@code elapsed}; returns the dollars added to the loan. */
    public double accrueFunding(Duration elapsed) {
        double paid = state.loan() * settings.fundingApr() * elapsed.toSeconds() / (365.0 * 86_400);
        if (paid > 0) {
            state = new State(state.startCapital(), state.startPrice(), state.coreUnits(), state.units(),
                    state.loan() + paid, state.overlayUnits(), state.overlayCost(), state.buys(), state.repays(),
                    state.takeProfits(), state.fundingPaid() + paid, false, state.startedAt(), state.lastChangeAt());
        }
        return paid;
    }

    /** Liquidation at the candle {@code low}; the snapshot just before it (at the liquidation price), empty otherwise. */
    public Optional<Snapshot> liquidateIfBelow(double low, Instant at) {
        double liq = liquidationPrice();
        if (state.liquidated() || liq <= 0 || low > liq) {
            return Optional.empty();
        }
        Snapshot before = snapshot(liq);
        state = new State(state.startCapital(), state.startPrice(), state.coreUnits(), 0, 0, 0, 0, state.buys(),
                state.repays(), state.takeProfits(), state.fundingPaid(), true, state.startedAt(), at);
        return Optional.of(before);
    }

    /** The price at which equity meets the maintenance margin; 0 without a loan. */
    public double liquidationPrice() {
        return state.loan() > 0 && state.units() > 0 ? state.loan() / (state.units() * (1 - settings.maintenanceMargin())) : 0;
    }

    /** The overlay's average buy price raised by the take profit; 0 without an overlay or a take profit. */
    public double takeProfitPrice() {
        return settings.takeProfitPct() > 0 && state.loan() > 0 && state.overlayUnits() > 0
                ? overlayAvgPrice() * (1 + settings.takeProfitPct() / 100) : 0;
    }

    public Snapshot snapshot(double price) {
        double position = state.units() * price;
        double equity = equity(price);
        return new Snapshot(price, equity, state.units(), position, state.loan(),
                equity > 0 ? position / equity : (position > 0 ? Double.POSITIVE_INFINITY : 0), liquidationPrice(),
                takeProfitPrice(), overlayAvgPrice(), state.coreUnits(),
                state.liquidated() ? 0 : state.units() - state.loan() / price, state.coreUnits() * price, state.startCapital());
    }

    public State state() {
        return state;
    }

    public Settings settings() {
        return settings;
    }

    private double overlayAvgPrice() {
        return state.overlayUnits() > 0 ? state.overlayCost() / state.overlayUnits() : 0;
    }

    private Fill repayAt(double price, Instant at, boolean takeProfit) {
        double usd = state.loan();
        double qty = Math.min(state.units(), usd / price);
        state = new State(state.startCapital(), state.startPrice(), state.coreUnits(), state.units() - qty, 0, 0, 0,
                state.buys(), state.repays() + 1, state.takeProfits() + (takeProfit ? 1 : 0), state.fundingPaid(), false,
                state.startedAt(), at);
        return new Fill(true, null, usd, qty, price, false, snapshot(price));
    }

    private Fill skip(String reason, double price) {
        return new Fill(false, reason, 0, 0, price, false, snapshot(price));
    }

    private double equity(double price) {
        return state.units() * price - state.loan();
    }
}
