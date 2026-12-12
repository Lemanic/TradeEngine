package pl.tradeengine.adapter.inbound.telegram;

import java.util.Objects;
import java.util.Optional;

/**
 * Odpowiedź na stuknięcie w przycisk: krótki komunikat pokazywany na chwilę u góry ekranu
 * ({@code toast}) i — opcjonalnie — nowa treść wiadomości, pod którą był przycisk.
 */
public record CallbackAnswer(String toast, Optional<BotReply> edit) {

    public CallbackAnswer {
        Objects.requireNonNull(toast, "toast");
        Objects.requireNonNull(edit, "edit");
    }
}
