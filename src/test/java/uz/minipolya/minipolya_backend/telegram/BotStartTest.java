package uz.minipolya.minipolya_backend.telegram;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.service.AuthService;
import uz.minipolya.minipolya_backend.service.UserService;
import uz.minipolya.minipolya_backend.util.TelegramUserData;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** /start: never a forced phone request; share_phone; a deep link; a blocked user. Telegram API mocked. */
class BotStartTest {

    private static final long TG = 5001L;

    /** The Uzbek /start banner caption: the same for a new user and a returning one. */
    static final String UZ_BANNER = "Assalomu alaykum! 👋\n\n"
            + "Futbol uchun kerakli hamma narsa MiniPolya da! ⚽️\n\n"
            + "Maydonlarni toping, bo'sh vaqtlarni ko'ring va onlayn band qiling 🏟\n\n"
            + "O'yin uchun sherik yoki raqib jamoa topish ham mumkin! 🤝\n\n"
            + "Savollaringiz bo'lsa:\n"
            + "📩 @minipolya_admin\n\n"
            + "Quyidagi tugmani bosing 🔽";

    private final BotFixture bot = new BotFixture();
    private final AuthService authService = mock(AuthService.class);
    private TelegramBotFlow flow;
    private User user;

    @BeforeEach
    void setUp() {
        user = User.builder().id(UUID.randomUUID()).telegramId(TG).name("Ali Valiyev").language("uz").build();
        when(authService.findOrCreateFromTelegram(any(TelegramUserData.class))).thenReturn(user);
        flow = bot.flow(authService, mock(UserService.class));
    }

    @Test
    void withoutAPhoneTheBannerIsTheOnlyMessageAndDoesNotAskForIt() {
        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        verify(authService).findOrCreateFromTelegram(argThat(data -> data.telegramId() == TG
                && "Ali".equals(data.firstName())));
        assertThat(bot.sent()).hasSize(1);
        BotFixture.Call banner = bot.sent().getFirst();
        assertThat(banner.method()).isEqualTo("sendPhoto");
        assertThat(banner.text()).isEqualTo(UZ_BANNER);
        assertThat(banner.params()).containsEntry("parse_mode", "HTML");
        assertThat(banner.webAppUrl()).isEqualTo(BotFixture.MINIAPP);
        assertThat(bot.sent()).noneMatch(BotFixture.Call::asksForContact);
    }

    @Test
    void theBannerHasOpenThenAddStadiumAndHelpButtons() {
        bot.properties.getBot().setSupportUsername("@minipolya_admin");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        assertThat(bot.last().markup()).isEqualTo(java.util.Map.of("inline_keyboard", List.of(
                List.of(java.util.Map.of("text", "⚽ MiniPolya'ni ochish",
                        "web_app", java.util.Map.of("url", BotFixture.MINIAPP))),
                List.of(java.util.Map.of("text", "🏟 Maydon qoʻshish",
                                "web_app", java.util.Map.of("url", BotFixture.MINIAPP + "?startapp=add_stadium")),
                        java.util.Map.of("text", "📞 Yordam", "url", "https://t.me/minipolya_admin")))));
    }

    @Test
    void withoutASupportUsernameThereIsNoHelpButton() {
        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        assertThat(bot.last().markup().toString()).contains("🏟 Maydon qoʻshish").doesNotContain("📞 Yordam");
    }

    @Test
    void theSharePhoneDeepLinkAsksForTheContactWithAOneTimeKeyboard() {
        flow.onMessage(BotFixture.message(TG, "Ali", "/start share_phone"));

        assertThat(bot.sent()).hasSize(1);
        BotFixture.Call call = bot.last();
        assertThat(call.method()).isEqualTo("sendMessage");
        assertThat(call.text()).isEqualTo(
                "Bron qilish uchun telefon raqamingiz kerak. Pastdagi «📱 Raqamni ulashish» tugmasini bosing 👇");
        assertThat(call.markup()).containsEntry("resize_keyboard", true)
                .containsEntry("one_time_keyboard", true)
                .containsEntry("input_field_placeholder", "Pastdagi tugmani bosing")
                .containsEntry("keyboard", List.of(List.of(
                        java.util.Map.of("text", "📱 Raqamni ulashish", "request_contact", true))));
    }

    @Test
    void theSharePhoneDeepLinkAlsoWorksForAUserWhoAlreadyHasAPhone() {
        user.setPhone("+998901234558");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start share_phone"));

        assertThat(bot.last().asksForContact()).isTrue();
    }

    @Test
    void aDeepLinkIsOnTheBannerButton() {
        flow.onMessage(BotFixture.message(TG, "Ali", "/start game_42"));

        assertThat(bot.sent()).hasSize(1);
        assertThat(bot.last().webAppUrl()).isEqualTo(BotFixture.MINIAPP + "?startapp=game_42");
    }

    @Test
    void withoutAMiniAppUrlTheBannerGoesOutWithNoButton() {
        bot.properties.getBot().setMiniappUrl("");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        assertThat(bot.sent()).hasSize(1);
        assertThat(bot.last().markup()).isNull();
    }

    @Test
    void aMiniAppUrlThatIsNotHttpsGivesNoButtonEither() {
        bot.properties.getBot().setMiniappUrl("http://localhost:5173");
        user.setPhone("+998901234558");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        assertThat(bot.sent()).hasSize(1);
        assertThat(bot.last().text()).isEqualTo(UZ_BANNER);
        assertThat(bot.last().markup()).isNull();
    }

    @Test
    void withAPhoneTheBannerWelcomesAndOpensTheMiniApp() {
        user.setPhone("+998901234558");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        assertThat(bot.sent()).hasSize(1);
        BotFixture.Call call = bot.last();
        assertThat(call.method()).isEqualTo("sendPhoto");
        assertThat(call.text()).isEqualTo(UZ_BANNER);
        assertThat(call.markup().toString()).contains("⚽ MiniPolya'ni ochish");
        assertThat(call.webAppUrl()).isEqualTo(BotFixture.MINIAPP);
    }

    @Test
    void theBannerIsUploadedOnceThenSentByItsFileId() {
        user.setPhone("+998901234558");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));
        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        verify(bot.api).upload(eq("sendPhoto"), any(), eq("photo"), any(byte[].class), eq("banner.png"));
        BotFixture.Call second = bot.last();
        assertThat(second.params().get("photo")).isEqualTo("BANNER-FILE-ID");
    }

    @Test
    void aDeepLinkIsPassedToTheMiniApp() {
        user.setPhone("+998901234558");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start game_0193a6b2-7c1d-7e2f-9a00-1234567890ab"));

        assertThat(bot.last().webAppUrl())
                .isEqualTo(BotFixture.MINIAPP + "?startapp=game_0193a6b2-7c1d-7e2f-9a00-1234567890ab");
    }

    @Test
    void anInvalidDeepLinkIsDropped() {
        user.setPhone("+998901234558");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start x\"><script>"));

        assertThat(bot.last().webAppUrl()).isEqualTo(BotFixture.MINIAPP);
    }

    @Test
    void noBannerCarriesTheTelegramName() {
        // The caption is the same for everyone, in every language: nothing a user typed into
        // their Telegram name reaches the HTML.
        flow.onMessage(BotFixture.message(TG, "<b>Ali</b> & Co", "/start", "ru"));

        assertThat(bot.sent().getFirst().text()).startsWith("Здравствуйте! 👋").doesNotContain("Ali");
    }

    @Test
    void theWelcomeSpeaksTheTelegramAppsLanguage() {
        flow.onMessage(BotFixture.message(TG, "Ali", "/start", "ru"));
        assertThat(bot.last().text()).startsWith("Здравствуйте! 👋");
        assertThat(bot.last().markup().toString()).contains("⚽ Открыть MiniPolya");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start", "en-US"));
        assertThat(bot.last().text()).startsWith("Hello! 👋");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start", "uz"));
        assertThat(bot.last().text()).isEqualTo(UZ_BANNER);
    }

    @Test
    void neverChosenAnyOtherOrNoTelegramLanguageGetsUzbek() {
        // A saved value the user never chose themselves does not count.
        user.setLanguage("ru");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start", "de"));
        assertThat(bot.last().text()).isEqualTo(UZ_BANNER);

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));
        assertThat(bot.last().text()).isEqualTo(UZ_BANNER);
    }

    @Test
    void theSharePhoneRequestIsInTheTelegramAppsLanguageToo() {
        flow.onMessage(BotFixture.message(TG, "Ali", "/start share_phone", "ru"));
        assertThat(bot.last().text()).startsWith("Для бронирования нужен ваш номер телефона");
    }

    @Test
    void aLanguageTheUserChoseBeatsTheTelegramApps() {
        user.setLanguage("ru");
        user.setLanguageChosenAt(java.time.OffsetDateTime.now());

        flow.onMessage(BotFixture.message(TG, "Ali", "/start", "en"));
        assertThat(bot.last().text()).startsWith("Здравствуйте! 👋");
        assertThat(bot.last().markup().toString()).contains("⚽ Открыть MiniPolya", "🏟 Добавить стадион");
        flow.onMessage(BotFixture.message(TG, "Ali", "/start share_phone", "en"));
        assertThat(bot.last().text()).startsWith("Для бронирования нужен ваш номер телефона");
    }

    @Test
    void choosingUzbekCountsTooAndIsKeptOverARussianTelegram() {
        user.setLanguage("uz");
        user.setLanguageChosenAt(java.time.OffsetDateTime.now());

        flow.onMessage(BotFixture.message(TG, "Ali", "/start", "ru"));
        assertThat(bot.last().text()).isEqualTo(UZ_BANNER);
    }

    @Test
    void aBlockedUserGetsOnlyTheBlockedMessageAndSupport() {
        user.setBlocked(true);
        bot.properties.getBot().setSupportUsername("@minipolya_support");

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        assertThat(bot.sent()).hasSize(1);
        BotFixture.Call call = bot.last();
        assertThat(call.method()).isEqualTo("sendMessage");
        assertThat(call.text()).isEqualTo("Hisobingiz bloklangan.\n\nYordam uchun: @minipolya_support");
        verify(bot.api, never()).upload(any(), any(), any(), any(), any());
    }

    @Test
    void withoutABannerFileIdTheTextStillGoesOutWhenTheUploadIsRefused() {
        when(bot.api.upload(eq("sendPhoto"), any(), eq("photo"), any(byte[].class), any()))
                .thenThrow(new TelegramApiException("sendPhoto", 400, "Bad Request: IMAGE_PROCESS_FAILED"));

        flow.onMessage(BotFixture.message(TG, "Ali", "/start"));

        assertThat(bot.last().method()).isEqualTo("sendMessage");
        assertThat(bot.last().text()).isEqualTo(UZ_BANNER);
        assertThat(bot.last().webAppUrl()).isEqualTo(BotFixture.MINIAPP);
    }

    @Test
    void commandsAreRecognisedWithTheBotNameAndAPayload() {
        assertThat(TelegramBotFlow.command("/start@MiniPolyaBot game_1")).isEqualTo("start");
        assertThat(TelegramBotFlow.argument("/start@MiniPolyaBot game_1")).isEqualTo("game_1");
        assertThat(TelegramBotFlow.command("hello")).isNull();
        assertThat(TelegramBotFlow.argument("/start")).isNull();
    }
}
