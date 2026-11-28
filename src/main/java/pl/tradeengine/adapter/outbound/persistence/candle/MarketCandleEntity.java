package pl.tradeengine.adapter.outbound.persistence.candle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.Getter;
import lombok.Setter;
import org.springframework.data.domain.Persistable;
import pl.tradeengine.domain.model.Timeframe;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Objects;

/**
 * {@link Persistable}, bo klucz jest nadawany przez nas, nie przez bazę: bez tego
 * {@code saveAll} robiłby {@code merge}, czyli SELECT przed każdym INSERT-em — przy rozgrzewce to
 * setki tysięcy zbędnych zapytań. Które świece są nowe, wie adapter.
 */
@Entity
@Getter
@Setter
@IdClass(MarketCandleEntity.Key.class)
@Table(name = "market_candle")
public class MarketCandleEntity implements Persistable<MarketCandleEntity.Key> {

    @Id
    @Column(name = "symbol", nullable = false, length = 32)
    private String symbol;

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "timeframe", nullable = false, length = 8)
    private Timeframe timeframe;

    @Id
    @Column(name = "open_time", nullable = false)
    private OffsetDateTime openTime;

    @Column(name = "open", nullable = false, precision = 38, scale = 18)
    private BigDecimal open;

    @Column(name = "high", nullable = false, precision = 38, scale = 18)
    private BigDecimal high;

    @Column(name = "low", nullable = false, precision = 38, scale = 18)
    private BigDecimal low;

    @Column(name = "close", nullable = false, precision = 38, scale = 18)
    private BigDecimal close;

    @Column(name = "volume", nullable = false, precision = 38, scale = 18)
    private BigDecimal volume;

    @Transient
    private boolean fresh = true;

    @Override
    public Key getId() {
        return new Key(symbol, timeframe, openTime);
    }

    @Override
    public boolean isNew() {
        return fresh;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        fresh = false;
    }

    /** Klucz złożony; wymagany przez {@code @IdClass}, stąd publiczny konstruktor bez argumentów. */
    @Getter
    @Setter
    public static class Key implements Serializable {
        private String symbol;
        private Timeframe timeframe;
        private OffsetDateTime openTime;

        public Key() {
        }

        public Key(String symbol, Timeframe timeframe, OffsetDateTime openTime) {
            this.symbol = symbol;
            this.timeframe = timeframe;
            this.openTime = openTime;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key
                    && Objects.equals(symbol, key.symbol)
                    && timeframe == key.timeframe
                    && Objects.equals(openTime == null ? null : openTime.toInstant(),
                    key.openTime == null ? null : key.openTime.toInstant());
        }

        @Override
        public int hashCode() {
            return Objects.hash(symbol, timeframe, openTime == null ? null : openTime.toInstant());
        }
    }
}
