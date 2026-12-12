package pl.tradeengine.backtest.scouts;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.scouts.ScoutPolicy.Exit;
import pl.tradeengine.backtest.scouts.ScoutPolicy.Recovery;
import pl.tradeengine.backtest.scouts.ScoutPolicy.Trigger;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Reason;
import pl.tradeengine.backtest.scouts.SignalTradeSimulator.Trade;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ScoutPolicyTest {

    private static final ScoutPolicy HIS = new ScoutPolicy(Trigger.FULL_SL, 1, 0.1, Exit.NET_GE_ZERO, Recovery.IMMEDIATE);

    /** Trades from a pattern: S = closed at the stop (−2%), L = closed at a signal below zero (−0.5%),
     *  w = a small win (+0.5%), W = a win of 2%. */
    private static List<Trade> trades(String pattern) {
        List<Trade> out = new ArrayList<>();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            double exit = switch (c) {
                case 'S' -> 98;
                case 'L' -> 99.5;
                case 'w' -> 100.5;
                default -> 102;
            };
            out.add(new Trade(i * 10L, 100, i, 1, i * 10L + 5, exit, c == 'S' ? Reason.SL : Reason.SIGNAL, false, 0));
        }
        return out;
    }

    @Test
    void startsAtFullSize() {
        assertThat(HIS.state(trades(""))).isEqualTo(1);
    }

    @Test
    void aFullStopSwitchesToScoutsAndTheFirstWinBringsTheFullSizeBack() {
        assertThat(HIS.state(trades("WS"))).isEqualTo(0.1);
        assertThat(HIS.state(trades("WSSS"))).isEqualTo(0.1);
        assertThat(HIS.state(trades("WSSSw"))).isEqualTo(1);
    }

    @Test
    void aLossAtTheSignalIsNoFullStopForHisRuleButIsForTheEa() {
        ScoutPolicy ea = new ScoutPolicy(Trigger.ANY_LOSS, 1, 0.01, Exit.NET_GE_ZERO, Recovery.IMMEDIATE);

        assertThat(HIS.state(trades("L"))).isEqualTo(1);
        assertThat(ea.state(trades("L"))).isEqualTo(0.01);
    }

    @Test
    void twoLossesInARowCanBeRequired() {
        ScoutPolicy two = new ScoutPolicy(Trigger.FULL_SL, 2, 0.1, Exit.NET_GE_ZERO, Recovery.IMMEDIATE);

        assertThat(two.state(trades("S"))).isEqualTo(1);
        assertThat(two.state(trades("SW"))).isEqualTo(1);
        assertThat(two.state(trades("SWS"))).isEqualTo(1);
        assertThat(two.state(trades("SS"))).isEqualTo(0.1);
    }

    @Test
    void aStricterExitNeedsAWinOfOnePercent() {
        ScoutPolicy strict = new ScoutPolicy(Trigger.FULL_SL, 1, 0.1, Exit.NET_GE_1PCT, Recovery.IMMEDIATE);

        assertThat(strict.state(trades("Sw"))).isEqualTo(0.1);
        assertThat(strict.state(trades("SW"))).isEqualTo(1);
    }

    @Test
    void steppedRecoveryClimbsOneStepPerWinAndALossOnTheWaySendsItBack() {
        ScoutPolicy stepped = new ScoutPolicy(Trigger.FULL_SL, 1, 0.1, Exit.NET_GE_ZERO, Recovery.STEPPED);

        assertThat(stepped.state(trades("SW"))).isEqualTo(0.25);
        assertThat(stepped.state(trades("SWW"))).isEqualTo(0.5);
        assertThat(stepped.state(trades("SWWW"))).isEqualTo(1);
        assertThat(stepped.state(trades("SWWS"))).isEqualTo(0.1);
    }

    @Test
    void virtualScoutsHaveSizeZero() {
        assertThat(new ScoutPolicy(Trigger.FULL_SL, 1, 0, Exit.NET_GE_ZERO, Recovery.IMMEDIATE).state(trades("S"))).isZero();
    }
}
