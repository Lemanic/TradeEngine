package pl.tradeengine.adapter.outbound.hyperliquid;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class RequestWeightBudgetTest {

    /** Zegar przesuwany recznie; "spanie" przesuwa go o tyle, ile budzet kazal czekac. */
    private static final class ManualClock extends Clock {
        private Instant now = Instant.parse("2026-11-28T10:00:00Z");
        private final List<Duration> sleeps = new ArrayList<>();

        void advance(Duration d) {
            now = now.plus(d);
        }

        void sleep(Duration d) {
            sleeps.add(d);
            advance(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final ManualClock clock = new ManualClock();

    private RequestWeightBudget budget(int perMinute) {
        return new RequestWeightBudget(perMinute, clock, clock::sleep);
    }

    @Test
    void startsWithAFullMinuteOfBudget_soTheFirstRequestsDoNotWait() {
        RequestWeightBudget budget = budget(600);

        for (int i = 0; i < 30; i++) {
            budget.acquire(20);
        }

        assertThat(clock.sleeps).isEmpty();
        assertThat(budget.available()).isCloseTo(0, within(1e-9));
    }

    @Test
    void waitsExactlyAsLongAsTheMissingWeightTakesToRefill() {
        // 600/min to 10 wagi na sekunde: brak 20 to 2 sekundy czekania.
        RequestWeightBudget budget = budget(600);
        budget.charge(600);

        budget.acquire(20);

        assertThat(clock.sleeps).containsExactly(Duration.ofSeconds(2));
    }

    @Test
    void refillsWithTime_butNeverAboveOneMinuteOfBudget() {
        RequestWeightBudget budget = budget(600);
        budget.charge(300);

        clock.advance(Duration.ofSeconds(10));
        assertThat(budget.available()).isCloseTo(400, within(1e-9));

        clock.advance(Duration.ofHours(1));
        assertThat(budget.available()).isCloseTo(600, within(1e-9));
    }

    @Test
    void aChargeAfterTheResponseCanPutTheBucketIntoDebt_andTheNextRequestPaysForIt() {
        // 5000 swiec z odpowiedzi to 84 wagi doliczone po fakcie, ponad to, co jest w wiadrze.
        RequestWeightBudget budget = budget(60);
        budget.acquire(20);
        budget.charge(84);

        assertThat(budget.available()).isCloseTo(-44, within(1e-9));

        budget.acquire(20);
        // brakuje 64 przy 1 wadze na sekunde
        assertThat(clock.sleeps).containsExactly(Duration.ofSeconds(64));
    }

    @Test
    void aRequestHeavierThanTheWholeBucketStillGoesThrough_whenTheBucketIsFull() {
        RequestWeightBudget budget = budget(10);

        budget.acquire(104);

        assertThat(clock.sleeps).isEmpty();
        assertThat(budget.available()).isCloseTo(0, within(1e-9));
    }

    @Test
    void rejectsANonPositiveBudget() {
        assertThatThrownBy(() -> budget(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anInterruptedWaitRestoresTheFlagAndFails() {
        RequestWeightBudget budget = new RequestWeightBudget(60, clock, d -> {
            throw new InterruptedException();
        });
        budget.charge(60);

        assertThatThrownBy(() -> budget.acquire(20)).isInstanceOf(IllegalStateException.class);
        assertThat(Thread.interrupted()).isTrue();
    }
}
