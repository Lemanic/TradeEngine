package pl.tradeengine.adapter.inbound.telegram;

import java.util.Optional;

/**
 * Obsługa tego, co przyszło do bota: tekstu i stuknięć w przyciski. Bot wywołuje go tylko dla
 * czatu właściciela ({@code app.telegram.chat-id}) — wszystko inne odrzuca, zanim tu dotrze.
 */
public interface TelegramCommandHandler {

    /** Odpowiedź do odesłania na czat, albo puste, gdy wiadomość nie jest komendą tego obsługującego. */
    Optional<BotReply> handle(String text);

    /** Odpowiedź na stuknięcie w przycisk z danymi {@code data}; puste, gdy to nie jego przycisk. */
    default Optional<CallbackAnswer> handleCallback(String data) {
        return Optional.empty();
    }
}
