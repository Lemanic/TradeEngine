package pl.tradeengine.adapter.inbound.telegram;

import java.util.List;
import java.util.Objects;

/**
 * Wiadomość bota: tekst i przyciski pod nim (każdy w osobnym wierszu). Bez przycisków — zwykła
 * wiadomość; przy edycji brak przycisków znaczy, że znikają.
 */
public record BotReply(String text, List<Button> buttons) {

    /**
     * Przycisk, którego stuknięcie wraca do bota jako {@code data}. Telegram przyjmuje najwyżej
     * 64 bajty — dlatego dane są krótkie ({@code pa:del:12}), a nie opisowe.
     */
    public record Button(String label, String data) {

        static final int MAX_DATA_BYTES = 64;

        public Button {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(data, "data");
            if (data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_DATA_BYTES) {
                throw new IllegalArgumentException("Dane przycisku dluzsze niz 64 bajty: " + data);
            }
        }
    }

    public BotReply {
        Objects.requireNonNull(text, "text");
        buttons = List.copyOf(buttons);
    }

    public static BotReply text(String text) {
        return new BotReply(text, List.of());
    }
}
