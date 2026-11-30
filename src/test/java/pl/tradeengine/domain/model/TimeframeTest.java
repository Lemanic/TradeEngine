package pl.tradeengine.domain.model;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TimeframeTest {

    @Test
    void shouldMapEveryCode_thatThePineScriptContractSends() {
        for (Timeframe tf : Timeframe.values()) {
            assertThat(Timeframe.fromCode(tf.name())).isEqualTo(tf);
        }
    }

    @Test
    void shouldMapTheMultiDayCodes() {
        // D2 i D3 nie przychodza z TradingView (f_tf_pretty zwraca "D1" dla kazdego dziennego
        // interwalu), tylko ze swiec skladanych w aplikacji — ale kody musza sie parsowac tak samo.
        assertThat(Timeframe.fromCode("D2")).isEqualTo(Timeframe.D2);
        assertThat(Timeframe.fromCode("D3")).isEqualTo(Timeframe.D3);
    }

    @Test
    void shouldDeclareTimeframesInAscendingDuration() {
        // Kolejnosc deklaracji to kolejnosc w Timeframe.values(), ktora StrategyController podaje
        // w komunikacie bledu, a D2/D3 zostaly wstawione w srodek enuma. Encje zapisuja nazwe
        // (EnumType.STRING), nie pozycje, wiec wstawienie nie przesuwa niczego w bazie.
        Timeframe[] values = Timeframe.values();
        for (int i = 1; i < values.length; i++) {
            assertThat(values[i].getDuration())
                    .as("%s po %s", values[i], values[i - 1])
                    .isGreaterThan(values[i - 1].getDuration());
        }
    }

    @Test
    void shouldThrow_whenCodeIsLowercase() {
        // fromCode to goly valueOf, wiec jest wrazliwy na wielkosc liter — inaczej niz
        // Direction.fromSignal, ktory podnosi do wielkich.
        assertThatThrownBy(() -> Timeframe.fromCode("h1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldThrow_whenCodeIsUnknown() {
        // To jest dokladnie ta sciezka, ktora TradingViewWebhookController zamienia na 400.
        assertThatThrownBy(() -> Timeframe.fromCode("M45"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Timeframe.fromCode(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void shouldExposeFixedDurations_withW1AsSevenDays() {
        // W1 to Duration.ofDays(7), bez semantyki kalendarzowej. Dzieki temu wszystkie lookbacki
        // liczone jako duration * N swiec sa dokladne i niezalezne od stref czasowych.
        assertThat(Timeframe.M1.getDuration()).isEqualTo(Duration.ofMinutes(1));
        assertThat(Timeframe.M15.getDuration()).isEqualTo(Duration.ofMinutes(15));
        assertThat(Timeframe.M30.getDuration()).isEqualTo(Duration.ofMinutes(30));
        assertThat(Timeframe.H4.getDuration()).isEqualTo(Duration.ofHours(4));
        assertThat(Timeframe.H8.getDuration()).isEqualTo(Duration.ofHours(8));
        assertThat(Timeframe.D1.getDuration()).isEqualTo(Duration.ofDays(1));
        assertThat(Timeframe.D2.getDuration()).isEqualTo(Duration.ofDays(2));
        assertThat(Timeframe.D3.getDuration()).isEqualTo(Duration.ofDays(3));
        assertThat(Timeframe.W1.getDuration()).isEqualTo(Duration.ofDays(7));

        // Konsekwencja dla FvgLtfConfirmationScenario: okno 40 swiec na M1 to rowne 40 minut.
        assertThat(Timeframe.M1.getDuration().multipliedBy(40)).isEqualTo(Duration.ofMinutes(40));
    }
}
