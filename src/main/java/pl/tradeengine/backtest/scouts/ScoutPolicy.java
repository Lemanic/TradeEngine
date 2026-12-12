package pl.tradeengine.backtest.scouts;

import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Reason;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.SizePolicy;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Trade;

import java.util.List;

/**
 * Mastermind's scouts as a {@link SizePolicy} (step 3 of {@code docs/zwiadowcy-sekwencyjnosc.md}): after a loss the
 * next entries go at {@code scoutSize}, the first win brings the full size back. The state is replayed from the
 * closed trades on every call, in exit order, so it depends only on what was known at the entry. Pure, no Spring.
 *
 * <ul>
 *   <li>{@link Trigger#FULL_SL}: only a trade closed at its stop (the page); {@link Trigger#ANY_LOSS}: any trade
 *       closed below zero after fees (the EA);</li>
 *   <li>{@code lossesToTrigger}: how many such trades in a row switch to scouts (1 as he does, or 2);</li>
 *   <li>{@link Exit#NET_GE_ZERO}: a trade at or above zero after fees ends the scouting (the EA);
 *       {@link Exit#NET_GE_1PCT}: only a win of at least 1%;</li>
 *   <li>{@link Recovery#IMMEDIATE}: straight back to 1; {@link Recovery#STEPPED}: 0.25, 0.5, then 1, one step per
 *       win, a loss on the way back returning to scouting.</li>
 * </ul>
 * Trades are counted whatever their size, scouts included — a scout's result is what decides.
 */
public record ScoutPolicy(Trigger trigger, int lossesToTrigger, double scoutSize, Exit exit, Recovery recovery)
        implements SizePolicy {

    public enum Trigger { FULL_SL, ANY_LOSS }

    public enum Exit { NET_GE_ZERO, NET_GE_1PCT }

    public enum Recovery { IMMEDIATE, STEPPED }

    private static final double[] STEPS = {0.25, 0.5, 1};

    public ScoutPolicy {
        if (lossesToTrigger < 1 || scoutSize < 0 || scoutSize > 1) {
            throw new IllegalArgumentException("need lossesToTrigger ≥ 1 and scoutSize in [0, 1]");
        }
    }

    @Override
    public double multiplier(long entryMs, List<Trade> closedBefore) {
        return state(closedBefore);
    }

    /** The multiplier after the trades, in exit order. */
    double state(List<Trade> closed) {
        boolean scouting = false;
        int step = STEPS.length - 1;
        int lossesInRow = 0;
        for (Trade t : closed) {
            boolean triggers = trigger == Trigger.FULL_SL ? t.reason() == Reason.SL : t.netPct() < 0;
            boolean ends = exit == Exit.NET_GE_ZERO ? t.netPct() >= 0 : t.netPct() >= 1;
            if (scouting) {
                if (ends) {
                    scouting = false;
                    step = recovery == Recovery.IMMEDIATE ? STEPS.length - 1 : 0;
                    lossesInRow = 0;
                }
                continue;
            }
            if (triggers) {
                lossesInRow++;
                if (lossesInRow >= lossesToTrigger || step < STEPS.length - 1) {
                    scouting = true;
                    lossesInRow = 0;
                }
            } else {
                lossesInRow = 0;
                if (step < STEPS.length - 1 && ends) {
                    step++;
                }
            }
        }
        return scouting ? scoutSize : STEPS[step];
    }

    public String label() {
        return String.format(java.util.Locale.ROOT, "%s×%d %s %s %s", trigger == Trigger.FULL_SL ? "SL" : "strata",
                lossesToTrigger, scoutSize == 0 ? "wirt." : String.valueOf(scoutSize),
                exit == Exit.NET_GE_ZERO ? "≥0" : "≥1%", recovery == Recovery.IMMEDIATE ? "od razu" : "stopniowo");
    }
}
