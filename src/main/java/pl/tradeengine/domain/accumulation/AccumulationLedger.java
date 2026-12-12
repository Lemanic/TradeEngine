package pl.tradeengine.domain.accumulation;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The virtual account of the accumulation dry run, sized by the <b>floor budget</b> of
 * {@code docs/momentum-accumulation-research.md} (parts 3.7–3.11): a perp account (cash below zero is a loan) with two
 * floors — the <b>survival floor</b> it must live through (at most {@code lossAtFloor} of the deposits lost there,
 * liquidation always lower) and the <b>target</b>, the end of the zone the budget is spent over — plus a base position
 * on the first buy and a leverage cap at the moment of buying. With the target at the survival floor it is the plain
 * floor budget of part 3.7. Pure, no Spring; mutable, not thread-safe.
 *
 * <ul>
 *     <li><b>room</b> = equity at the survival floor − what must be left there ({@code (1 − lossAtFloor)} × deposits)
 *     − funding reserved for {@code fundingReserveDays}. A dollar bought at p loses {@code (p − floor) / p} of itself
 *     by the floor, so the same room buys more the lower the price.</li>
 *     <li><b>buy</b>: the room is spread evenly over the {@code stepPct} levels between the last buy and the target;
 *     a signal pays for every level passed since the last buy, so buying depends on how far the price fell, not on how
 *     many signals came; at or below the target whatever room is left. The first buy adds the base position,
 *     {@code basePositionShare} × equity, before the packet is sized. Then cut to {@code maxLeverage} × equity; below
 *     {@code minOrderUsd} skipped (the levels keep counting, the next signal buys them).</li>
 *     <li><b>sell</b>: {@link SellMode#REPAY_LOAN} sells only the BTC that pays back the loan — leverage back to 1x,
 *     every BTC bought with own money stays; {@link SellMode#HOLD} never sells.</li>
 *     <li><b>top-ups</b>: planned deposits, each once, the first time the price is at or below its level.</li>
 *     <li><b>funding</b> on the whole position, charged by the caller per elapsed time; <b>liquidation</b> when equity at
 *     the candle low falls to the maintenance margin — the account is then zero and buys nothing more.</li>
 * </ul>
 * No fees and no slippage.
 */
public final class AccumulationLedger {

    public enum SellMode { REPAY_LOAN, HOLD }

    /** A planned deposit: {@code usd} the first time the price is at or below {@code price}. */
    public record TopUp(double price, double usd) {}

    /**
     * @param floorPrice        the survival floor: the account must live through it
     * @param targetPrice       the end of the buying zone (≥ floorPrice): the budget is spread over the levels down to it
     * @param lossAtFloor       share of the deposits that may be lost if the price stops at the survival floor
     * @param basePositionShare share of equity bought at once on the first buy, on top of its packet
     */
    public record Settings(double startCapital, double floorPrice, double targetPrice, double lossAtFloor,
                           double maxLeverage, double basePositionShare, double stepPct, double fundingApr,
                           int fundingReserveDays, double maintenanceMargin, double minOrderUsd, List<TopUp> topUps,
                           SellMode sellMode) {
        public Settings {
            if (startCapital <= 0 || floorPrice <= 0 || targetPrice < floorPrice || lossAtFloor <= 0 || lossAtFloor > 1
                    || maxLeverage < 1 || basePositionShare < 0 || basePositionShare > maxLeverage
                    || stepPct <= 0 || stepPct >= 100 || fundingApr < 0 || fundingReserveDays < 0
                    || maintenanceMargin < 0 || maintenanceMargin >= 1 || minOrderUsd < 0) {
                throw new IllegalArgumentException("invalid ledger settings");
            }
            // highest level first — that is the order the price reaches them in
            topUps = topUps.stream().sorted(Comparator.comparingDouble(TopUp::price).reversed()).toList();
            Objects.requireNonNull(sellMode, "sellMode");
        }
    }

    /**
     * Everything that has to survive a restart. {@code refPrice} is the price the next buy counts its levels from (the
     * last buy or sale), 0 before the first.
     */
    public record State(double startCapital, double deposited, double cash, double btc, double spentUsd, int buys,
                        int sells, double refPrice, int topUpsDone, double fundingPaid, boolean liquidated,
                        Instant startedAt, Instant lastSignalAt) {
        public static State start(double capital, Instant at) {
            return new State(capital, capital, capital, 0, 0, 0, 0, 0, 0, 0, false, at, null);
        }
    }

    /**
     * What a buy or a sale did, with the ledger after it at the same price. {@code capped}: cut to the leverage cap;
     * {@code baseUsd}: the part of {@code usd} that was the base position (first buy only).
     */
    public record Fill(boolean done, String reason, double usd, double btc, double price, boolean capped, double baseUsd,
                       Snapshot after) {}

    /** The ledger marked at a price. {@code liquidationPrice} is 0 without a loan. */
    public record Snapshot(double equity, double cash, double btc, double positionUsd, double loan, double leverage,
                           double liquidationPrice, double deposited, double returnPct) {}

    private final Settings settings;
    private State state;

    public AccumulationLedger(Settings settings, State state) {
        this.settings = settings;
        this.state = Objects.requireNonNull(state, "state");
    }

    public Fill buy(double price, Instant at) {
        return buy(price, at, 1);
    }

    /**
     * A buy whose packet (not the base) is {@code packetMultiplier} times the floor-budget packet, still under the
     * leverage cap — research only ({@code docs/momentum-accumulation-research.md} 3.25, a bigger buy when the H4
     * trough is a bullish divergence). The budget left for later levels shrinks by what this one takes.
     */
    public Fill buy(double price, Instant at, double packetMultiplier) {
        if (!(packetMultiplier > 0)) {
            throw new IllegalArgumentException("packetMultiplier must be positive");
        }
        Optional<String> blocked = blocked();
        if (blocked.isPresent()) {
            return skip(blocked.get(), price);
        }
        double floor = settings.floorPrice();
        if (price <= floor) {
            return skip(String.format(java.util.Locale.ROOT, "cena na dnie przetrwania %.0f lub niżej — bez zakupów", floor), price);
        }
        double equity = equity(price);
        if (equity <= 0) {
            return skip("kapitał wyczerpany", price);
        }
        // the first buy pays for one level: as if the last buy had been one step higher
        double ref = state.refPrice() > 0 ? state.refPrice() : price / (1 - step());
        if (price >= ref) {
            return skip(String.format(java.util.Locale.ROOT, "cena nie niżej niż ostatni zakup (%.0f)", ref), price);
        }
        double capRoom = settings.maxLeverage() * equity - state.btc() * price;
        if (capRoom <= 1e-9) {
            return skip(String.format(java.util.Locale.ROOT, "limit %.1fx pełny", settings.maxLeverage()), price);
        }
        // the base position comes first and is part of what the packet is then sized against
        double base = state.buys() == 0 ? Math.min(settings.basePositionShare() * equity, capRoom) : 0;
        double cash = state.cash() - base;
        double btc = state.btc() + base / price;
        double target = settings.targetPrice();
        double share = price > target ? Math.min(1, steps(ref, price) / steps(ref, target)) : 1;
        double room = cash + btc * floor - (1 - settings.lossAtFloor()) * state.deposited()
                - fundingFor(btc * price, Duration.ofDays(settings.fundingReserveDays()));
        double packet = room > 0 ? room * share * price / (price - floor) * packetMultiplier : 0;
        double packetCap = settings.maxLeverage() * equity - btc * price;
        boolean capped = packet > packetCap;
        packet = Math.max(0, Math.min(packet, packetCap));
        double usd = base + packet;
        if (usd < settings.minOrderUsd()) {
            return skip(room <= 0 ? "budżet do dna wykorzystany"
                    : String.format(java.util.Locale.ROOT, "%.2f USD poniżej minimum %.0f USD", usd, settings.minOrderUsd()), price);
        }
        double qty = usd / price;
        state = new State(state.startCapital(), state.deposited(), state.cash() - usd, state.btc() + qty,
                state.spentUsd() + usd, state.buys() + 1, state.sells(), price, state.topUpsDone(), state.fundingPaid(),
                false, state.startedAt(), at);
        return new Fill(true, null, usd, qty, price, capped, base, snapshot(price));
    }

    public Fill sell(double price, Instant at) {
        Optional<String> blocked = blocked();
        if (blocked.isPresent()) {
            return skip(blocked.get(), price);
        }
        if (settings.sellMode() == SellMode.HOLD) {
            return skip("tryb trzymania — bez sprzedaży", price);
        }
        double loan = -state.cash();
        if (loan <= 1e-9) {
            return skip("brak pożyczki do spłaty", price);
        }
        double qty = Math.min(state.btc(), loan / price);
        if (qty * price < settings.minOrderUsd()) {
            return skip(String.format(java.util.Locale.ROOT, "spłata %.2f USD poniżej minimum %.0f USD", qty * price,
                    settings.minOrderUsd()), price);
        }
        state = new State(state.startCapital(), state.deposited(), state.cash() + qty * price, state.btc() - qty,
                state.spentUsd(), state.buys(), state.sells() + 1, price, state.topUpsDone(), state.fundingPaid(), false,
                state.startedAt(), at);
        return new Fill(true, null, qty * price, qty, price, false, 0, snapshot(price));
    }

    /** The next planned deposit due at this price, if any; applied. Call until empty — the price may pass several. */
    public Optional<TopUp> topUp(double price) {
        List<TopUp> plan = settings.topUps();
        if (state.liquidated() || state.topUpsDone() >= plan.size() || price > plan.get(state.topUpsDone()).price()) {
            return Optional.empty();
        }
        TopUp due = plan.get(state.topUpsDone());
        state = new State(state.startCapital(), state.deposited() + due.usd(), state.cash() + due.usd(), state.btc(),
                state.spentUsd(), state.buys(), state.sells(), state.refPrice(), state.topUpsDone() + 1,
                state.fundingPaid(), false, state.startedAt(), state.lastSignalAt());
        return Optional.of(due);
    }

    /** Funding on the whole position for {@code elapsed} at {@code price}; returns the dollars paid. */
    public double accrueFunding(double price, Duration elapsed) {
        double paid = fundingFor(state.btc() * price, elapsed);
        if (paid > 0) {
            state = new State(state.startCapital(), state.deposited(), state.cash() - paid, state.btc(), state.spentUsd(),
                    state.buys(), state.sells(), state.refPrice(), state.topUpsDone(), state.fundingPaid() + paid,
                    state.liquidated(), state.startedAt(), state.lastSignalAt());
        }
        return paid;
    }

    /**
     * Liquidation if equity at the candle {@code low} is at or below the maintenance margin: the account is zero and
     * blocked. Returns the snapshot just before it (at the liquidation price), empty when nothing happened.
     */
    public Optional<Snapshot> liquidateIfBelow(double low, Instant at) {
        if (state.liquidated() || state.btc() <= 0) {
            return Optional.empty();
        }
        if (state.cash() + state.btc() * low > settings.maintenanceMargin() * state.btc() * low) {
            return Optional.empty();
        }
        Snapshot before = snapshot(Math.max(low, liquidationPrice()));
        state = new State(state.startCapital(), state.deposited(), 0, 0, state.spentUsd(), state.buys(), state.sells(),
                state.refPrice(), state.topUpsDone(), state.fundingPaid(), true, state.startedAt(), at);
        return Optional.of(before);
    }

    public Snapshot snapshot(double price) {
        double position = state.btc() * price;
        double equity = equity(price);
        double loan = Math.max(0, -state.cash());
        return new Snapshot(equity, state.cash(), state.btc(), position, loan,
                equity > 0 ? position / equity : (position > 0 ? Double.POSITIVE_INFINITY : 0), liquidationPrice(),
                state.deposited(), (equity / state.deposited() - 1) * 100);
    }

    /** The price at which equity meets the maintenance margin; 0 without a loan (nothing to liquidate). */
    public double liquidationPrice() {
        double loan = -state.cash();
        return loan > 0 && state.btc() > 0 ? loan / (state.btc() * (1 - settings.maintenanceMargin())) : 0;
    }

    public State state() {
        return state;
    }

    public Settings settings() {
        return settings;
    }

    private Optional<String> blocked() {
        return state.liquidated() ? Optional.of("konto zlikwidowane") : Optional.empty();
    }

    private Fill skip(String reason, double price) {
        return new Fill(false, reason, 0, 0, price, false, 0, snapshot(price));
    }

    private double equity(double price) {
        return state.cash() + state.btc() * price;
    }

    private double step() {
        return settings.stepPct() / 100;
    }

    /** How many {@code stepPct} levels lie between two prices (fractional). */
    private double steps(double from, double to) {
        return Math.log(to / from) / Math.log(1 - step());
    }

    private double fundingFor(double positionUsd, Duration elapsed) {
        return positionUsd * settings.fundingApr() * elapsed.toSeconds() / (365.0 * 86_400);
    }
}
