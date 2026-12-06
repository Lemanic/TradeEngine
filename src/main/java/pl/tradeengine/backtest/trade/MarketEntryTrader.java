package pl.tradeengine.backtest.trade;

import pl.tradeengine.domain.model.PriceCandle;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Long-only execution for alert-driven backtests: a planned alert becomes a market order for the open
 * of the next bar, one position at a time, a fixed share of equity at risk.
 *
 * <p>Per bar: {@link #onBar} first (fill the pending order at the open, then let the position meet the
 * bar's range), then the caller brings its indicators up to the bar's close and hands any alert's plan
 * to {@link #onSignal}. An alert while a position is open is recorded as
 * {@link SignalOutcome#POSITION_OPEN}.
 */
public class MarketEntryTrader {

    private final double riskPerTrade;
    private final double breakEvenAtR;
    private final List<SignalPlan> signals = new ArrayList<>();
    private final List<Trade> trades = new ArrayList<>();
    private double equity;
    private SignalPlan pending;
    private int pendingIndex = -1;
    private OpenPosition position;

    public MarketEntryTrader(double initialCapital, double riskPerTrade, double breakEvenAtR) {
        this.equity = initialCapital;
        this.riskPerTrade = riskPerTrade;
        this.breakEvenAtR = breakEvenAtR;
    }

    public void onBar(PriceCandle bar) {
        if (pending != null) {
            Optional<OpenPosition> entered = OpenPosition.enter(pending, bar, equity * riskPerTrade, breakEvenAtR);
            signals.set(pendingIndex, pending.withOutcome(entered.isPresent() ? SignalOutcome.TRADED : SignalOutcome.GAP_SKIPPED));
            position = entered.orElse(null);
            pending = null;
        }
        if (position != null) {
            Optional<Trade> exit = position.exitOn(bar, equity);
            if (exit.isPresent()) {
                trades.add(exit.get());
                equity = exit.get().equityAfter();
                position = null;
            }
        }
    }

    /** Records the plan of an alert made at the close of the last bar; a planned one enters at the next open. */
    public SignalPlan onSignal(SignalPlan plan) {
        if (position != null && plan.outcome() == SignalOutcome.PLANNED) {
            plan = plan.withOutcome(SignalOutcome.POSITION_OPEN);
        }
        signals.add(plan);
        if (plan.outcome() == SignalOutcome.PLANNED) {
            pending = plan;
            pendingIndex = signals.size() - 1;
        }
        return plan;
    }

    /** Marks a position still open on the last bar; call once, after the replay. */
    public void finish(PriceCandle lastBar) {
        if (position != null) {
            trades.add(position.markOpenAtEnd(lastBar, equity));
            position = null;
        }
    }

    /** One per {@link #onSignal}, in order, with the outcome each one ended with. */
    public List<SignalPlan> signals() {
        return signals;
    }

    public List<Trade> trades() {
        return trades;
    }
}
