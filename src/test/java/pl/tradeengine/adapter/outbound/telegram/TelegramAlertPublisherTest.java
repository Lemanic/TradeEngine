package pl.tradeengine.adapter.outbound.telegram;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import pl.tradeengine.adapter.inbound.telegram.BotReply;
import pl.tradeengine.adapter.inbound.telegram.CallbackAnswer;
import pl.tradeengine.adapter.inbound.telegram.TelegramCommandHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tylko odbiór komend i przycisków — konstruktor publishera rejestruje bota w Telegramie, więc
 * testowane są statyczne decyzje, które bot wywołuje dla każdej wiadomości i każdego stuknięcia,
 * oraz to, jak odpowiedź zamienia się na obiekty Bot API.
 */
class TelegramAlertPublisherTest {

    private static final String OWNER = "-1001234567890";

    private final List<String> seen = new ArrayList<>();
    private final TelegramCommandHandler echo = new TelegramCommandHandler() {
        @Override
        public Optional<BotReply> handle(String text) {
            seen.add(text);
            return text.startsWith("/alert") ? Optional.of(BotReply.text("ok: " + text)) : Optional.empty();
        }

        @Override
        public Optional<CallbackAnswer> handleCallback(String data) {
            seen.add(data);
            return data.startsWith("pa:")
                    ? Optional.of(new CallbackAnswer("ok: " + data, Optional.empty()))
                    : Optional.empty();
        }
    };

    private static Update tap(long chatId, String data) {
        Message message = new Message();
        message.setChat(new Chat(chatId, "supergroup"));
        message.setMessageId(77);
        CallbackQuery query = new CallbackQuery();
        query.setId("q1");
        query.setMessage(message);
        query.setData(data);
        Update update = new Update();
        update.setCallbackQuery(query);
        return update;
    }

    private static Update message(long chatId, String text) {
        Message message = new Message();
        message.setChat(new Chat(chatId, "supergroup"));
        message.setText(text);
        Update update = new Update();
        update.setMessage(message);
        return update;
    }

    @Test
    void answersTheOwnersChat() {
        assertThat(TelegramAlertPublisher.reply(message(-1001234567890L, "/alert btc 1"), OWNER, List.of(echo)))
                .contains(BotReply.text("ok: /alert btc 1"));
    }

    @Test
    void anyOtherChatIsIgnoredBeforeAHandlerSeesIt() {
        assertThat(TelegramAlertPublisher.reply(message(42L, "/alert btc 1"), OWNER, List.of(echo))).isEmpty();
        assertThat(seen).isEmpty();
    }

    @Test
    void anUpdateWithoutTextIsIgnored() {
        Update update = new Update();
        assertThat(TelegramAlertPublisher.reply(update, OWNER, List.of(echo))).isEmpty();

        Update photo = message(-1001234567890L, null);
        assertThat(TelegramAlertPublisher.reply(photo, OWNER, List.of(echo))).isEmpty();
    }

    @Test
    void textNoHandlerClaimsGetsNoAnswer() {
        assertThat(TelegramAlertPublisher.reply(message(-1001234567890L, "dzięki"), OWNER, List.of(echo))).isEmpty();
    }

    @Test
    void aFailingHandlerAnswersWithAnError() {
        TelegramCommandHandler failing = text -> {
            throw new IllegalStateException("boom");
        };

        assertThat(TelegramAlertPublisher.reply(message(-1001234567890L, "/alert"), OWNER, List.of(failing)))
                .hasValueSatisfying(reply -> assertThat(reply.text()).startsWith("❌"));
    }

    // --- przyciski -------------------------------------------------------------------------------

    @Test
    void aTapInTheOwnersChatReachesTheHandler() {
        assertThat(TelegramAlertPublisher.callback(tap(-1001234567890L, "pa:del:1"), OWNER, List.of(echo)))
                .contains(new CallbackAnswer("ok: pa:del:1", Optional.empty()));
    }

    @Test
    void aTapFromAnyOtherChatIsIgnoredBeforeAHandlerSeesIt() {
        assertThat(TelegramAlertPublisher.callback(tap(42L, "pa:del:1"), OWNER, List.of(echo))).isEmpty();
        assertThat(seen).isEmpty();
    }

    @Test
    void aTapNoHandlerClaimsIsStillAnswered_soTheButtonStopsSpinning() {
        assertThat(TelegramAlertPublisher.callback(tap(-1001234567890L, "other:1"), OWNER, List.of(echo)))
                .contains(new CallbackAnswer("Nieznany przycisk", Optional.empty()));
    }

    @Test
    void aTextMessageIsNotATap_andATapIsNotATextMessage() {
        assertThat(TelegramAlertPublisher.callback(message(-1001234567890L, "/alert"), OWNER, List.of(echo))).isEmpty();
        assertThat(TelegramAlertPublisher.reply(tap(-1001234567890L, "pa:del:1"), OWNER, List.of(echo))).isEmpty();
    }

    @Test
    void aTapUnderAMessageTheBotCanNoLongerSeeIsIgnored() {
        Update update = tap(-1001234567890L, "pa:del:1");
        update.getCallbackQuery().setMessage(null);

        assertThat(TelegramAlertPublisher.callback(update, OWNER, List.of(echo))).isEmpty();
    }

    @Test
    void buttonsGoOneUnderAnother() {
        InlineKeyboardMarkup keyboard = TelegramAlertPublisher.keyboard(new BotReply("lista", List.of(
                new BotReply.Button("❌ #1", "pa:list-del:1"), new BotReply.Button("❌ #2", "pa:list-del:2"))));

        assertThat(keyboard.getKeyboard()).hasSize(2).allSatisfy(row -> assertThat(row).hasSize(1));
        assertThat(keyboard.getKeyboard().get(1).get(0))
                .extracting(InlineKeyboardButton::getText, InlineKeyboardButton::getCallbackData)
                .containsExactly("❌ #2", "pa:list-del:2");
        assertThat(TelegramAlertPublisher.keyboard(BotReply.text("bez"))).isNull();
    }

    @Test
    void anEditWithoutButtonsRemovesThem() {
        EditMessageText edit = TelegramAlertPublisher.edit(-1001234567890L, 77, BotReply.text("🚫 anulowany"));

        assertThat(edit.getChatId()).isEqualTo(OWNER);
        assertThat(edit.getMessageId()).isEqualTo(77);
        assertThat(edit.getText()).isEqualTo("🚫 anulowany");
        assertThat(edit.getReplyMarkup()).isNull();
    }
}
