package pl.tradeengine.adapter.inbound.telegram;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BotReplyTest {

    @Test
    void buttonDataUpToTelegramsSixtyFourBytes() {
        assertThat(new BotReply.Button("x", "a".repeat(64)).data()).hasSize(64);
        assertThatThrownBy(() -> new BotReply.Button("x", "a".repeat(65)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theLongestAlertNumberFitsInTheListButton() {
        assertThat(new BotReply.Button("x", PriceAlertCommands.CANCEL_FROM_LIST + Long.MAX_VALUE).data())
                .startsWith("pa:list-del:");
    }
}
