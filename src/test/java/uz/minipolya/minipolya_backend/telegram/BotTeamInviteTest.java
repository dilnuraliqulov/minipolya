package uz.minipolya.minipolya_backend.telegram;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.InviteRateLimitedException;
import uz.minipolya.minipolya_backend.service.AuthService;
import uz.minipolya.minipolya_backend.service.UserService;
import uz.minipolya.minipolya_backend.util.TelegramUserData;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** /start team_&lt;code&gt; in the bot chat: the team's name and a button to the join screen. */
@ExtendWith(OutputCaptureExtension.class)
class BotTeamInviteTest {

    private static final long TG = 6001L;
    private static final String CODE = "AbCdEfGhIjKlMnOpQrSt_-";

    private final BotFixture bot = new BotFixture();
    private final AuthService authService = mock(AuthService.class);
    private TelegramBotFlow flow;

    @BeforeEach
    void setUp() {
        User user = User.builder().id(UUID.randomUUID()).telegramId(TG).name("Aziz").language("uz").build();
        when(authService.findOrCreateFromTelegram(any(TelegramUserData.class))).thenReturn(user);
        when(bot.teamService.inviteTeamName(anyString())).thenReturn(Optional.empty());
        when(bot.teamService.inviteTeamName(CODE)).thenReturn(Optional.of("Chilonzor <Lions>"));
        flow = bot.flow(authService, mock(UserService.class));
    }

    @Test
    void aValidCodeNamesTheTeamAndOpensTheSameJoinScreen() {
        flow.onMessage(BotFixture.message(TG, "Aziz", "/start team_" + CODE));

        BotFixture.Call call = bot.last();
        assertThat(call.text()).isEqualTo("<b>⚽ «Chilonzor &lt;Lions&gt;» jamoasiga taklif qilindingiz!</b>\n\n"
                + "Qoʻshilish uchun pastdagi tugmani bosing 👇");
        assertThat(call.markup().toString()).contains("⚽ Jamoaga qoʻshilish");
        assertThat(call.webAppUrl()).isEqualTo(BotFixture.MINIAPP + "?startapp=team_" + CODE);
        assertThat(bot.sent()).noneMatch(BotFixture.Call::asksForContact);
    }

    @Test
    void theTelegramAppsLanguageIsUsed() {
        flow.onMessage(BotFixture.message(TG, "Aziz", "/start team_" + CODE, "ru"));

        assertThat(bot.last().text()).startsWith("<b>⚽ Вас пригласили в команду «Chilonzor &lt;Lions&gt;»!</b>");
        assertThat(bot.last().markup().toString()).contains("⚽ Вступить в команду");
    }

    @Test
    void anUnknownOrRenewedCodeSaysSoWithoutTheCodeInTheLog(CapturedOutput output) {
        flow.onMessage(BotFixture.message(TG, "Aziz", "/start team_Renewed0000000000000000"));

        assertThat(bot.last().text()).isEqualTo("Bu havola endi ishlamaydi. Jamoa sardoridan yangisini soʻrang.");
        assertThat(bot.last().webAppUrl()).isEqualTo(BotFixture.MINIAPP);
        assertThat(output.getAll()).contains("[invite] unknown or renewed code opened in the bot")
                .doesNotContain("Renewed0000");
    }

    @Test
    void guessingCodesInTheBotIsRateLimitedToo() {
        for (int i = 0; i < 10; i++) {
            flow.onMessage(BotFixture.message(TG, "Aziz", "/start team_Guess" + i + "xxxxxxxxxxxxxxxx"));
        }
        assertThatThrownBy(() -> flow.onMessage(BotFixture.message(TG, "Aziz", "/start team_" + CODE)))
                .isInstanceOf(InviteRateLimitedException.class);
    }
}
