package pl.tradeengine.application.service.accumulation;

import org.junit.jupiter.api.Test;
import pl.tradeengine.domain.model.Timeframe;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DryRunIntervalTest {

    @Test
    void aCollectedTimeframeIsNotDerived() {
        DryRunInterval h8 = DryRunInterval.parse("H8");

        assertThat(h8).isEqualTo(DryRunInterval.of(Timeframe.H8));
        assertThat(h8.timeframe()).contains(Timeframe.H8);
        assertThat(h8.derived()).isFalse();
    }

    @Test
    void m10IsBuiltFromM5() {
        DryRunInterval m10 = DryRunInterval.parse("M10");

        assertThat(m10.duration()).isEqualTo(Duration.ofMinutes(10));
        assertThat(m10.derived()).isTrue();
        assertThat(m10).hasToString("M10");
    }

    @Test
    void refusesWhatIsNoInterval() {
        assertThatThrownBy(() -> DryRunInterval.parse("10m")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DryRunInterval.parse("M0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DryRunInterval.parse(null)).isInstanceOf(IllegalArgumentException.class);
    }
}
