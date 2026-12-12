package pl.tradeengine.domain.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.accumulation.AccumulationRule.Bar;
import pl.tradeengine.domain.accumulation.AccumulationRule.Gate;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The gate research filters use (bias, ATR spacing). The rule itself is pinned on real candles through the backtest
 * simulator and the dry run; these bars only spell out what a gate may and may not change.
 */
class AccumulationRuleTest {

    private static final Instant T0 = Instant.parse("2026-12-12T00:00:00Z");
    private int minute;

    @Test
    void aClosedGateGivesNoSignalAndLeavesTheWindowForALaterTrough() {
        AccumulationRule rule = inACycleWithAnOpenWindow();

        assertThat(rule.onEntry(trough(100), new Gate(false, 1))).isEmpty();
        assertThat(rule.onEntry(trough(99.5), new Gate(true, 1))).isPresent();
    }

    @Test
    void theGatesSpacingReplacesTheConfiguredOne() {
        AccumulationRule rule = inACycleWithAnOpenWindow();
        assertThat(rule.onEntry(trough(100))).isPresent();
        reopenWindow(rule);

        // 2% lower passes the configured 1%, but not a gate asking for 3%
        assertThat(rule.onEntry(trough(98), new Gate(true, 3))).isEmpty();
        assertThat(rule.onEntry(trough(98), new Gate(true, 1))).isPresent();
    }

    @Test
    void withoutAGateTheRuleBehavesAsBefore() {
        AccumulationRule rule = inACycleWithAnOpenWindow();

        assertThat(rule.onEntry(trough(100))).isPresent();
        assertThat(rule.onEntry(trough(90))).as("one buy per window").isEmpty();
    }

    // ── fixtures ──

    private AccumulationRule inACycleWithAnOpenWindow() {
        AccumulationRule rule = new AccumulationRule(new AccumulationRule.Config(-60, -50, 1, 3));
        rule.onContext(bar(100, -70, -65, false, true));   // context below −60, falling: a cycle starts
        reopenWindow(rule);
        return rule;
    }

    private void reopenWindow(AccumulationRule rule) {
        rule.onWindow(bar(100, -40, -45, true, false));    // a trough closes the previous window
        rule.onWindow(bar(100, -55, -50, false, true));    // falling below −50: a new window
    }

    private Bar trough(double close) {
        return bar(close, -70, -75, true, false);
    }

    private Bar bar(double close, double wt1, double wt2, boolean crossUp, boolean crossDown) {
        Instant open = T0.plusSeconds(60L * 5 * minute++);
        return new Bar(open, open.plusSeconds(300), close + 1, close - 1, close, wt1, wt2, crossUp, crossDown);
    }
}
