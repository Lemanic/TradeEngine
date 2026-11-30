package pl.tradeengine.adapter.outbound.hyperliquid;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Wiadro żetonów na wagę zapytań REST do Hyperliquid. Limit giełdy to 1200 wagi na minutę na IP,
 * wspólny dla wszystkiego, co aplikacja wysyła z tej maszyny — dlatego świece dostają tylko część,
 * a reszta zostaje dla alertów o filach (~27/min) i portfela, które budżetu nie liczą.
 *
 * <p>Wiadro napełnia się równomiernie do pełnej minuty budżetu. Wagę płaci się w dwóch ratach,
 * bo {@code candleSnapshot} waży 20 plus 1 za każde 60 <em>zwróconych</em> świec, a ile ich wróci,
 * wiadomo dopiero po odpowiedzi: {@link #acquire} czeka na część stałą, {@link #charge} dolicza
 * resztę i może zadłużyć wiadro — wtedy czeka następne zapytanie. Liczenie z góry z zakresu
 * zawyżałoby koszt kilkukrotnie (D1 z zakresu 5000 dni to w praktyce ~1100 świec).
 */
public class RequestWeightBudget {

    /** Usypia wątek — wydzielone, żeby testy nie czekały naprawdę. */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final int weightPerMinute;
    private final Clock clock;
    private final Sleeper sleeper;
    private double tokens;
    private Instant lastRefill;

    public RequestWeightBudget(int weightPerMinute, Clock clock, Sleeper sleeper) {
        if (weightPerMinute <= 0) {
            throw new IllegalArgumentException("budżet musi być dodatni: " + weightPerMinute);
        }
        this.weightPerMinute = weightPerMinute;
        this.clock = clock;
        this.sleeper = sleeper;
        this.tokens = weightPerMinute;
        this.lastRefill = clock.instant();
    }

    public static RequestWeightBudget perMinute(int weightPerMinute) {
        return new RequestWeightBudget(weightPerMinute, Clock.systemUTC(), duration -> Thread.sleep(duration));
    }

    /** Czeka, aż w wiadrze będzie {@code weight} żetonów, i je zabiera. */
    public synchronized void acquire(int weight) {
        int needed = Math.min(weight, weightPerMinute);
        refill();
        while (tokens < needed) {
            long waitMillis = (long) Math.ceil((needed - tokens) * 60_000d / weightPerMinute);
            try {
                sleeper.sleep(Duration.ofMillis(Math.max(waitMillis, 1)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("przerwano czekanie na budżet zapytań", e);
            }
            refill();
        }
        tokens -= needed;
    }

    /** Dolicza wagę znaną dopiero po odpowiedzi; nie czeka, najwyżej zadłuża wiadro. */
    public synchronized void charge(int weight) {
        refill();
        tokens -= weight;
    }

    /** Ile żetonów jest teraz w wiadrze — dla testów i logów. */
    synchronized double available() {
        refill();
        return tokens;
    }

    private void refill() {
        Instant now = clock.instant();
        long elapsedMillis = Duration.between(lastRefill, now).toMillis();
        if (elapsedMillis > 0) {
            tokens = Math.min(weightPerMinute, tokens + elapsedMillis * weightPerMinute / 60_000d);
            lastRefill = now;
        }
    }
}
