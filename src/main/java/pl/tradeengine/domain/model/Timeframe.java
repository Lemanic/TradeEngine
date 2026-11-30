package pl.tradeengine.domain.model;

import lombok.Getter;

import java.time.Duration;

@Getter
public enum Timeframe {
    M1(Duration.ofMinutes(1)),
    M3(Duration.ofMinutes(3)),
    M5(Duration.ofMinutes(5)),
    M15(Duration.ofMinutes(15)),
    M30(Duration.ofMinutes(30)),
    H1(Duration.ofHours(1)),
    H2(Duration.ofHours(2)),
    H4(Duration.ofHours(4)),
    H8(Duration.ofHours(8)),
    H12(Duration.ofHours(12)),
    D1(Duration.ofDays(1)),
    D2(Duration.ofDays(2)),
    D3(Duration.ofDays(3)),
    W1(Duration.ofDays(7));

    public static Timeframe fromCode(String code) {
        return Timeframe.valueOf(code);
    }

    private final Duration duration;

    Timeframe(Duration duration) { this.duration = duration; }

}
