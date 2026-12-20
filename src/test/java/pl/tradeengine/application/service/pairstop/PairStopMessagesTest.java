package pl.tradeengine.application.service.pairstop;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class PairStopMessagesTest {

    @Test
    void moneyAlwaysShowsTheSign_andDropsZeroCents() {
        assertThat(PairStopMessages.money(new BigDecimal("-10"))).isEqualTo("−10 $");
        assertThat(PairStopMessages.money(new BigDecimal("0.5"))).isEqualTo("+0,50 $");
        assertThat(PairStopMessages.money(new BigDecimal("-10.125"))).isEqualTo("−10,13 $");
        assertThat(PairStopMessages.money(new BigDecimal("0.004"))).isEqualTo("0 $");
        assertThat(PairStopMessages.money(new BigDecimal("1234.5"))).isEqualTo("+1234,50 $");
    }

    @Test
    void distanceHasNoSign() {
        assertThat(PairStopMessages.distance(new BigDecimal("30.1"), new BigDecimal("0.5"))).isEqualTo("29,60 $");
    }

    @Test
    void ratioKeepsFiveSignificantDigits() {
        assertThat(PairStopMessages.ratio(new BigDecimal("0.0341234567"))).isEqualTo("0,034123");
    }
}
