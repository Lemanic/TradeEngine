package pl.tradeengine.adapter.outbound.telegram;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import pl.tradeengine.adapter.inbound.telegram.BotReply;
import pl.tradeengine.adapter.inbound.telegram.CallbackAnswer;
import pl.tradeengine.adapter.inbound.telegram.TelegramCommandHandler;
import pl.tradeengine.domain.model.AlertToSend;
import pl.tradeengine.domain.port.AlertPublisher;

import java.util.List;
import java.util.Optional;

/**
 * Bot na tokenie aplikacji: wysyła alerty strategii i odbiera komendy oraz stuknięcia w przyciski
 * ({@link TelegramCommandHandler}).
 *
 * <p>Jedno i drugie przyjmuje <b>tylko z czatu {@code app.telegram.chat-id}</b> — bota może znaleźć
 * każdy, a {@code /alert} zapisuje do bazy. Wiadomość albo stuknięcie z innego czatu jest logowane
 * i pomijane bez odpowiedzi.
 *
 * <p>Po stronie Telegrama nic nie trzeba konfigurować: przyciski pod wiadomością działają dla
 * każdego bota, a stuknięcia przychodzą tym samym long pollingiem co wiadomości.
 *
 * <p>To jedyny long polling na tym tokenie; drugi dałby 409 od Telegrama (dlatego
 * {@code TelegramNotificationPublisher} tylko POST-uje). Wiadomości wysłane, gdy aplikacja nie
 * działała, Telegram dostarcza po starcie — komenda z czasu przestoju wykona się wtedy.
 */
@Slf4j
@Service
@Primary
@Profile("prod")
public class TelegramAlertPublisher implements AlertPublisher {

    private final SimpleTelegramBot bot;

    public TelegramAlertPublisher(@Value("${app.telegram.bot-token}") String botToken,
                                  @Value("${app.telegram.chat-id}") String chatId,
                                  List<TelegramCommandHandler> commandHandlers) {
        this.bot = new SimpleTelegramBot(botToken, chatId, commandHandlers);
        try {
            TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
            botsApi.registerBot(this.bot);
            log.info("Telegram bot registered successfully!");
        } catch (TelegramApiException e) {
            log.error("Error registering Telegram bot", e);
        }
    }

    /**
     * Odpowiedź na wiadomość: tylko tekst z czatu właściciela, pierwsza odpowiedź spośród
     * obsługujących; wyjątek obsługującego kończy się odpowiedzią o błędzie.
     */
    static Optional<BotReply> reply(Update update, String ownerChatId, List<TelegramCommandHandler> handlers) {
        if (!update.hasMessage() || !update.getMessage().hasText()) {
            return Optional.empty();
        }
        if (!fromOwner(update.getMessage().getChatId(), ownerChatId)) {
            return Optional.empty();
        }
        String text = update.getMessage().getText();
        for (TelegramCommandHandler handler : handlers) {
            try {
                Optional<BotReply> reply = handler.handle(text);
                if (reply.isPresent()) {
                    return reply;
                }
            } catch (RuntimeException e) {
                log.error("Komenda Telegrama nie obsluzona: {}", e.toString(), e);
                return Optional.of(BotReply.text("❌ Błąd obsługi komendy — szczegóły w logu."));
            }
        }
        return Optional.empty();
    }

    /**
     * Odpowiedź na stuknięcie w przycisk: tylko pod wiadomością z czatu właściciela. Stuknięcie,
     * którego nikt nie obsłużył, też dostaje odpowiedź — bez niej Telegram kręci kółkiem na
     * przycisku jeszcze kilkanaście sekund.
     */
    static Optional<CallbackAnswer> callback(Update update, String ownerChatId,
                                             List<TelegramCommandHandler> handlers) {
        if (!update.hasCallbackQuery()) {
            return Optional.empty();
        }
        CallbackQuery query = update.getCallbackQuery();
        if (query.getMessage() == null || query.getData() == null
                || !fromOwner(query.getMessage().getChatId(), ownerChatId)) {
            return Optional.empty();
        }
        for (TelegramCommandHandler handler : handlers) {
            try {
                Optional<CallbackAnswer> answer = handler.handleCallback(query.getData());
                if (answer.isPresent()) {
                    return answer;
                }
            } catch (RuntimeException e) {
                log.error("Przycisk Telegrama nie obsluzony: {}", e.toString(), e);
                return Optional.of(new CallbackAnswer("Błąd — szczegóły w logu", Optional.empty()));
            }
        }
        return Optional.of(new CallbackAnswer("Nieznany przycisk", Optional.empty()));
    }

    private static boolean fromOwner(Long chatId, String ownerChatId) {
        String from = String.valueOf(chatId);
        if (!ownerChatId.equals(from)) {
            log.warn("Wiadomosc z obcego czatu {} pominieta", from);
            return false;
        }
        return true;
    }

    /** Przyciski jeden pod drugim; {@code null}, gdy ich nie ma — wtedy edycja je usuwa. */
    static InlineKeyboardMarkup keyboard(BotReply reply) {
        if (reply.buttons().isEmpty()) {
            return null;
        }
        return new InlineKeyboardMarkup(reply.buttons().stream()
                .map(button -> {
                    InlineKeyboardButton inline = new InlineKeyboardButton(button.label());
                    inline.setCallbackData(button.data());
                    return List.of(inline);
                })
                .toList());
    }

    static EditMessageText edit(Long chatId, Integer messageId, BotReply reply) {
        EditMessageText edit = new EditMessageText(reply.text());
        edit.setChatId(chatId);
        edit.setMessageId(messageId);
        edit.setReplyMarkup(keyboard(reply));
        return edit;
    }

    @Override
    public void publish(List<AlertToSend> alerts) {
        for (AlertToSend alert : alerts) {
            bot.sendMessage(BotReply.text(alert.toString()));
        }
    }

    private static class SimpleTelegramBot extends TelegramLongPollingBot {
        private final String chatId;
        private final List<TelegramCommandHandler> commandHandlers;

        public SimpleTelegramBot(String botToken, String chatId, List<TelegramCommandHandler> commandHandlers) {
            super(botToken);
            this.chatId = chatId;
            this.commandHandlers = List.copyOf(commandHandlers);
        }

        @Override
        public void onUpdateReceived(Update update) {
            if (update.hasCallbackQuery()) {
                callback(update, chatId, commandHandlers).ifPresent(answer -> answer(update.getCallbackQuery(), answer));
                return;
            }
            reply(update, chatId, commandHandlers).ifPresent(this::sendMessage);
        }

        private void answer(CallbackQuery query, CallbackAnswer answer) {
            AnswerCallbackQuery toast = new AnswerCallbackQuery(query.getId());
            toast.setText(answer.toast());
            try {
                execute(toast);
            } catch (TelegramApiException e) {
                log.warn("Nie udalo sie odpowiedziec na przycisk: {}", e.getMessage());
            }
            answer.edit().ifPresent(reply -> {
                try {
                    execute(edit(query.getMessage().getChatId(), query.getMessage().getMessageId(), reply));
                } catch (TelegramApiException e) {
                    // Np. treść bez zmian albo wiadomość za stara do edycji — anulowanie i tak się
                    // wykonało, a komunikat już poszedł.
                    log.warn("Nie udalo sie zmienic wiadomosci po przycisku: {}", e.getMessage());
                }
            });
        }

        @Override
        public String getBotUsername() {
            return "TradeEngineBot";
        }

        public void sendMessage(BotReply reply) {
            SendMessage sendMessage = new SendMessage();
            sendMessage.setChatId(chatId);
            sendMessage.setText(reply.text());
            sendMessage.setReplyMarkup(keyboard(reply));
            try {
                execute(sendMessage);
                log.info("Sent alert to Telegram: {}", reply.text());
            } catch (TelegramApiException e) {
                log.error("Failed to send message to Telegram", e);
            }
        }
    }
}
