package pl.tradeengine.backtest.scouts;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.scouts.LossClustering.Outcome;
import pl.tradeengine.backtest.scouts.LossClustering.Result;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Reason;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Trade;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class LossClusteringTest {

    /** Non-overlapping outcomes, one per hour, from a pattern like "LLLWWW". */
    private static List<Outcome> sequence(String pattern) {
        List<Outcome> out = new ArrayList<>();
        for (int i = 0; i < pattern.length(); i++) {
            out.add(new Outcome(i * 10L, i * 10L + 5, pattern.charAt(i) == 'L'));
        }
        return out;
    }

    @Test
    void findsLossesThatComeTogether() {
        Result r = LossClustering.of(sequence("LLLLLLWWWWWWLLLLLLWWWWWWLLLLLLWWWWWW"), 2000, 1);

        assertThat(r.pLossAfterLoss()).isGreaterThan(0.8);
        assertThat(r.pLossAfterWin()).isLessThan(0.2);
        assertThat(r.diffP()).isLessThan(0.01);
        assertThat(r.runsZ()).isLessThan(-3);
        assertThat(r.meanLossStreak()).isEqualTo(6);
        assertThat(r.streakP()).isLessThan(0.01);
    }

    @Test
    void findsNothingInAnAlternatingSequence() {
        Result r = LossClustering.of(sequence("LWLWLWLWLWLWLWLWLWLWLWLWLWLWLW"), 2000, 1);

        assertThat(r.pLossAfterLoss()).isZero();
        assertThat(r.diffP()).isGreaterThan(0.5);
        assertThat(r.runsZ()).isGreaterThan(3);
    }

    @Test
    void pairsEachOutcomeOnlyWithOneThatEndedBeforeItStarted() {
        // B starts while A is still open, so B's known predecessor is none; C starts after both ended: B ended last
        List<Outcome> o = List.of(new Outcome(0, 100, true), new Outcome(50, 80, false), new Outcome(120, 130, true));

        assertThat(LossClustering.knownPredecessors(o)).containsExactly(-1, -1, 0);
    }

    @Test
    void theKnownPredecessorIsTheOneThatEndedLast() {
        List<Outcome> o = List.of(new Outcome(0, 100, true), new Outcome(50, 80, false), new Outcome(150, 160, true));

        // both ended before 150; A ended later (100 > 80)
        assertThat(LossClustering.knownPredecessors(o)).containsExactly(-1, -1, 0);
    }

    @Test
    void aCycleLosesWhenItsTradesLoseInSum() {
        List<Trade> t = List.of(
                new Trade(0, 100, 1, 1, 10, 99, Reason.SL, false, 0),
                new Trade(5, 98, 1, 1, 20, 101, Reason.TP, false, 0),
                new Trade(30, 100, 2, 1, 40, 99, Reason.SL, false, 0));

        List<Outcome> c = LossClustering.cycles(t);

        assertThat(c).extracting(Outcome::loss).containsExactly(false, true);
        assertThat(c.getFirst().startMs()).isZero();
        assertThat(c.getFirst().endMs()).isEqualTo(20);
    }

    @Test
    void runsZMatchesTheTextbookFormula() {
        // LLWW: n1 = n2 = 2, 2 runs; E = 3, var = 2·2·2·(8−4)/(16·3) = 2/3
        assertThat(LossClustering.runsZ(new boolean[]{true, true, false, false})).isCloseTo(-1 / Math.sqrt(2.0 / 3), within(1e-9));
    }
}
