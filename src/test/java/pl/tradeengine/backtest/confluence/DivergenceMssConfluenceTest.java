package pl.tradeengine.backtest.confluence;

import org.junit.jupiter.api.Test;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence.Alert;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence.Divergence;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence.Mss;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class DivergenceMssConfluenceTest {

    private static final ZonedDateTime T0 = ZonedDateTime.parse("2026-12-05T10:00:00Z");

    private final DivergenceMssConfluence confluence = new DivergenceMssConfluence(Duration.ofHours(4));

    private static ZonedDateTime at(double hours) {
        return T0.plusMinutes(Math.round(hours * 60));
    }

    private static Divergence div(double hours) {
        return new Divergence(at(hours), 100);
    }

    private static Mss mss(double hours) {
        return new Mss(at(hours), 110, at(hours - 2));
    }

    @Test
    void bothMssAfterTheDivergence_alertOnTheLastOne() {
        assertThat(confluence.onDivergence(div(0))).isEmpty();
        assertThat(confluence.onLowerTfMss(mss(1))).isEmpty();

        Optional<Alert> alert = confluence.onHigherTfMss(mss(3));

        assertThat(alert).hasValueSatisfying(a -> {
            assertThat(a.time()).isEqualTo(at(3));
            assertThat(a.divergence().time()).isEqualTo(at(0));
            assertThat(a.lowerTf().time()).isEqualTo(at(1));
            assertThat(a.higherTf().time()).isEqualTo(at(3));
        });
    }

    @Test
    void bothMssBeforeTheDivergence_alertOnTheDivergence() {
        confluence.onHigherTfMss(mss(-3));
        confluence.onLowerTfMss(mss(-0.25));

        assertThat(confluence.onDivergence(div(0))).hasValueSatisfying(a -> assertThat(a.time()).isEqualTo(at(0)));
    }

    @Test
    void oneMssBeforeAndOneAfter_alertOnTheLater() {
        confluence.onLowerTfMss(mss(-2));
        assertThat(confluence.onDivergence(div(0))).isEmpty();

        assertThat(confluence.onHigherTfMss(mss(2))).hasValueSatisfying(a -> assertThat(a.time()).isEqualTo(at(2)));
    }

    @Test
    void mssExactlyOneWindowAway_counts() {
        confluence.onHigherTfMss(mss(-4));
        confluence.onDivergence(div(0));

        assertThat(confluence.onLowerTfMss(mss(4))).isPresent();
    }

    @Test
    void mssJustBeyondTheWindow_doesNotCount() {
        confluence.onHigherTfMss(mss(-4.25));
        confluence.onDivergence(div(0));

        assertThat(confluence.onLowerTfMss(mss(1))).isEmpty();
        assertThat(confluence.onLowerTfMss(mss(4.25))).isEmpty();
    }

    @Test
    void mssOnOnlyOneTimeframe_isNoAlert() {
        confluence.onDivergence(div(0));
        confluence.onLowerTfMss(mss(1));

        assertThat(confluence.onLowerTfMss(mss(2))).isEmpty();
    }

    @Test
    void aDivergenceFiresOnce() {
        confluence.onDivergence(div(0));
        confluence.onLowerTfMss(mss(1));
        assertThat(confluence.onHigherTfMss(mss(2))).isPresent();

        assertThat(confluence.onLowerTfMss(mss(3))).isEmpty();
        assertThat(confluence.onHigherTfMss(mss(3.5))).isEmpty();
    }

    @Test
    void twoDivergencesCompletedByOneEvent_giveOneAlert_forTheNewer() {
        confluence.onDivergence(div(0));
        confluence.onDivergence(div(1));
        confluence.onLowerTfMss(mss(1.5));

        assertThat(confluence.onHigherTfMss(mss(2))).hasValueSatisfying(a ->
                assertThat(a.divergence().time()).isEqualTo(at(1)));
        assertThat(confluence.onLowerTfMss(mss(2.5))).isEmpty();
    }

    @Test
    void anMssCanCompleteALaterDivergence() {
        confluence.onHigherTfMss(mss(0));
        confluence.onDivergence(div(1));
        assertThat(confluence.onLowerTfMss(mss(1.25))).isPresent();

        // Both MSS are still within 4h of a new divergence, so it completes on arrival.
        assertThat(confluence.onDivergence(div(3.5))).hasValueSatisfying(a -> {
            assertThat(a.time()).isEqualTo(at(3.5));
            assertThat(a.lowerTf().time()).isEqualTo(at(1.25));
            assertThat(a.higherTf().time()).isEqualTo(at(0));
        });
    }

    @Test
    void picksTheMssNearestToTheDivergence() {
        confluence.onLowerTfMss(mss(-3));
        confluence.onLowerTfMss(mss(-0.5));
        confluence.onHigherTfMss(mss(-1));

        assertThat(confluence.onDivergence(div(0))).hasValueSatisfying(a ->
                assertThat(a.lowerTf().time()).isEqualTo(at(-0.5)));
    }

    @Test
    void twoMssCloseToEachOtherButFarFromTheDivergence_doNotPair() {
        confluence.onDivergence(div(0));
        confluence.onLowerTfMss(mss(5));

        assertThat(confluence.onHigherTfMss(mss(5.5))).isEmpty();
    }
}
