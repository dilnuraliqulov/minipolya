package uz.minipolya.minipolya_backend.telegram;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.dto.request.UpdateUserRequest;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.PhoneTakenException;
import uz.minipolya.minipolya_backend.service.AuthService;
import uz.minipolya.minipolya_backend.service.InviteRateLimiter;
import uz.minipolya.minipolya_backend.service.TeamService;
import uz.minipolya.minipolya_backend.service.TelegramBotService;
import uz.minipolya.minipolya_backend.service.UserService;
import uz.minipolya.minipolya_backend.util.PhoneMask;
import uz.minipolya.minipolya_backend.util.TelegramUserData;
import uz.minipolya.minipolya_backend.util.UzbekPhone;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the bot does with a private message or an inline-button press. Every user is found
 * or created through {@link AuthService#findOrCreateFromTelegram}, the same code as the Mini
 * App sign-in, and spoken to in their saved {@code user.language}. A blocked user gets only
 * the blocked message.
 *
 * <p>The bot never insists on the phone: /start welcomes and opens the Mini App, which asks
 * for the phone when an action needs it. {@code /start share_phone} (the Mini App's fallback
 * deep link) is the one place the bot asks, with the request_contact keyboard. A contact —
 * from that keyboard or from the Mini App's {@code requestContact} — lands in {@link #contact}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelegramBotFlow {

    /** callback_data of the /language buttons: "lang:uz", "lang:ru", "lang:en". */
    static final String LANGUAGE_CALLBACK = "lang:";
    /** {@code t.me/<bot>?start=share_phone}: the Mini App sends the user here for their phone. */
    static final String SHARE_PHONE = "share_phone";
    /** {@code t.me/<bot>?start=team_<code>}: a team invite opened in the bot chat. */
    static final String TEAM_INVITE_PREFIX = "team_";

    /** The start parameter that opens the Mini App on "Maydon qoʻshish" (its startRoute). */
    static final String ADD_STADIUM_PARAM = "add_stadium";

    private final AuthService authService;
    private final UserService userService;
    private final TelegramBotService bot;
    private final TelegramBanner banner;
    private final BotTexts texts;
    private final AppProperties appProperties;
    private final TelegramClients telegramClients;
    private final TeamService teamService;
    private final InviteRateLimiter inviteRateLimiter;

    public void onMessage(JsonNode message) {
        JsonNode from = message.path("from");
        if (!from.path("id").canConvertToLong() || from.path("is_bot").asBoolean(false)) {
            return;
        }
        long chatId = message.path("chat").path("id").asLong();
        User user = authService.findOrCreateFromTelegram(userData(from));
        String language = BotTexts.language(user.getLanguage());

        if (user.isBlocked()) {
            bot.send(chatId, blocked(language), TelegramKeyboards.removeKeyboard());
            return;
        }

        if (message.has("contact")) {
            contact(chatId, user, from, message.path("contact"), language);
            return;
        }

        String text = message.path("text").asString("").trim();
        String command = command(text);
        if ("start".equals(command)) {
            start(chatId, user, from, startLanguage(user, from), argument(text));
        } else if ("help".equals(command)) {
            bot.send(chatId, texts.get(language, "help") + supportLine(language), openButton(language, null));
        } else if ("language".equals(command)) {
            bot.send(chatId, texts.get(language, "language.choose"), languageButtons());
        } else {
            // Anything else: point at the Mini App. The phone is asked for there, when needed.
            bot.send(chatId, texts.get(language, "open.hint"), openButton(language, null));
        }
    }

    /**
     * An inline-button press. Only the /language buttons ({@code lang:uz|ru|en}) exist: the
     * choice is saved as {@code user.language} through the same profile update as the Mini
     * App, and the message is edited to confirm it in the new language.
     */
    public void onCallbackQuery(JsonNode callbackQuery) {
        String callbackId = callbackQuery.path("id").asString("");
        JsonNode from = callbackQuery.path("from");
        JsonNode message = callbackQuery.path("message");
        String data = callbackQuery.path("data").asString("");
        if (!from.path("id").canConvertToLong() || !data.startsWith(LANGUAGE_CALLBACK)
                || !message.path("message_id").canConvertToLong()) {
            bot.answerCallbackQuery(callbackId);
            return;
        }
        long chatId = message.path("chat").path("id").asLong();
        long messageId = message.path("message_id").asLong();
        User user = authService.findOrCreateFromTelegram(userData(from));
        if (user.isBlocked()) {
            bot.answerCallbackQuery(callbackId);
            bot.editMessageText(chatId, messageId, blocked(BotTexts.language(user.getLanguage())), null);
            return;
        }
        String chosen = data.substring(LANGUAGE_CALLBACK.length());
        if (!BotTexts.LANGUAGES.contains(chosen)) {
            bot.answerCallbackQuery(callbackId);
            return;
        }
        userService.updateProfile(user.getId(), UpdateUserRequest.builder().language(chosen).build());
        bot.answerCallbackQuery(callbackId);
        bot.editMessageText(chatId, messageId, texts.get(chosen, "language.saved"), null);
    }

    /** Each language in its own name, so anyone can find theirs whatever the current one is. */
    static Map<String, Object> languageButtons() {
        return TelegramKeyboards.inline(List.of(
                TelegramKeyboards.callbackButton("🇺🇿 Oʻzbekcha", LANGUAGE_CALLBACK + "uz"),
                TelegramKeyboards.callbackButton("🇷🇺 Русский", LANGUAGE_CALLBACK + "ru"),
                TelegramKeyboards.callbackButton("🇬🇧 English", LANGUAGE_CALLBACK + "en")));
    }

    // ---- /start ----

    /**
     * The banner and its buttons, and nothing else: /start no longer asks for the phone —
     * the Mini App asks for it at the first booking ("Profilingizni toʻldiring").
     */
    private void start(long chatId, User user, JsonNode from, String language, String payload) {
        if (SHARE_PHONE.equals(payload)) {
            bot.send(chatId, texts.get(language, "share.ask"), askPhoneKeyboard(language));
            return;
        }
        String invite = StartPayloads.valid(payload).orElse(null);
        if (invite != null && invite.startsWith(TEAM_INVITE_PREFIX)) {
            teamInvite(chatId, user, language, invite);
            return;
        }
        String startParam = StartPayloads.valid(payload).orElse(null);
        String firstName = TelegramHtml.escape(firstName(user, from));
        banner.send(chatId, texts.get(language, "start.welcome", "firstName", firstName),
                startButtons(language, startParam));
    }

    /**
     * {@code /start team_<code>}: the team's name and a button that opens the Mini App on the
     * same join screen ({@code startapp=team_<code>}). An unknown or renewed code says so and
     * offers the app. Counted against the same limit as the Mini App's look-ups; the code is
     * never logged.
     */
    private void teamInvite(long chatId, User user, String language, String startParam) {
        inviteRateLimiter.acquire("tg:" + user.getTelegramId(), "user:" + user.getId());
        String code = startParam.substring(TEAM_INVITE_PREFIX.length());
        String teamName = teamService.inviteTeamName(code).orElse(null);
        if (teamName == null) {
            log.info("[invite] unknown or renewed code opened in the bot by user={}", user.getId());
            bot.send(chatId, texts.get(language, "team.invite_invalid"), openButton(language, null));
            return;
        }
        String url = miniAppUrl(startParam);
        Map<String, Object> button = url == null ? null
                : TelegramKeyboards.inline(List.of(TelegramKeyboards.webAppButton(
                        texts.get(language, "button.join_team"), url)));
        bot.send(chatId, texts.get(language, "team.invite", "team", TelegramHtml.escape(teamName)), button);
    }

    /**
     * The /start keyboard: "open MiniPolya" on its own row, then "add a stadium" (the Mini App
     * opened on its add-stadium wizard) and "help" (a chat with SUPPORT_USERNAME). A button
     * whose target is not configured is left out; no buttons at all gives null.
     */
    Map<String, Object> startButtons(String language, String startParam) {
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        String open = miniAppUrl(startParam);
        if (open != null) {
            rows.add(List.of(TelegramKeyboards.webAppButton(texts.get(language, "button.open"), open)));
        }
        List<Map<String, Object>> second = new ArrayList<>();
        String addStadium = miniAppUrl(ADD_STADIUM_PARAM);
        if (addStadium != null) {
            second.add(TelegramKeyboards.webAppButton(texts.get(language, "button.add_stadium"), addStadium));
        }
        String support = supportUsername();
        if (support != null) {
            second.add(TelegramKeyboards.urlButton(texts.get(language, "button.help"), "https://t.me/" + support));
        }
        if (!second.isEmpty()) {
            rows.add(second);
        }
        if (open == null) {
            log.warn("[telegram] MINIAPP_URL is missing or not https: no open button");
        }
        return rows.isEmpty() ? null : TelegramKeyboards.inlineRows(rows);
    }

    // ---- The contact ----

    /**
     * A shared contact, from the reply keyboard or from the Mini App's requestContact (which
     * arrives the same way, also for a user who never pressed /start): only the sender's own
     * (contact.user_id == from.id), only an Uzbek number, and never one another account
     * already has. Then saved as verified — replacing an older phone — confirmed masked with
     * the keyboard removed, and followed by the open button.
     */
    private void contact(long chatId, User user, JsonNode from, JsonNode contact, String language) {
        long fromId = from.path("id").asLong();
        if (!contact.path("user_id").canConvertToLong() || contact.path("user_id").asLong() != fromId) {
            log.info("[telegram] user={} sent a contact that is not their own: refused", fromId);
            bot.send(chatId, texts.get(language, "contact.not_own"), askPhoneKeyboard(language));
            return;
        }
        String phone = uzbekPhone(contact.path("phone_number").asString("")).orElse(null);
        if (phone == null) {
            log.info("[telegram] user={} shared a non-Uzbek number", fromId);
            bot.send(chatId, texts.get(language, "contact.not_uzbek"), TelegramKeyboards.removeKeyboard());
            return;
        }
        boolean confirmed;
        try {
            confirmed = userService.saveVerifiedPhone(user.getId(), phone, UserService.PhoneSource.BOT);
        } catch (PhoneTakenException ex) {
            log.warn("[telegram] user={} shared {}, which another account already has: not saved",
                    fromId, PhoneMask.mask(phone));
            bot.send(chatId, texts.get(language, "contact.taken") + supportLine(language),
                    TelegramKeyboards.removeKeyboard());
            return;
        }
        if (confirmed) {
            // The Mini App, polling GET /api/users/me, picks it up from here. Never the number.
            log.info("[phone] user={} phone confirmed via polling/bot (client {})",
                    user.getId(), telegramClients.lastClient(fromId));
        }
        bot.send(chatId, texts.get(language, "contact.saved", "phone", PhoneMask.mask(phone)),
                TelegramKeyboards.removeKeyboard());
        bot.send(chatId, texts.get(language, "contact.next"), openButton(language, null));
    }

    /** {@code +998XXXXXXXXX} from however Telegram wrote it; empty for any other country. */
    static Optional<String> uzbekPhone(String raw) {
        return UzbekPhone.normalise(raw);
    }

    // ---- Shared pieces ----

    private String blocked(String language) {
        return texts.get(language, "blocked") + supportLine(language);
    }

    /** "\n\nYordam uchun: @support", or nothing when SUPPORT_USERNAME is not set. */
    String supportLine(String language) {
        String name = supportUsername();
        if (name == null) {
            return "";
        }
        return "\n\n" + texts.get(language, "support", "support", TelegramHtml.escape(name));
    }

    /** SUPPORT_USERNAME without the @, or null when it is not set. */
    private String supportUsername() {
        String support = appProperties.getBot().getSupportUsername();
        if (support == null || support.isBlank()) {
            return null;
        }
        return support.trim().startsWith("@") ? support.trim().substring(1) : support.trim();
    }

    Map<String, Object> askPhoneKeyboard(String language) {
        return TelegramKeyboards.requestContact(texts.get(language, "button.share_phone"),
                texts.get(language, "placeholder.share_phone"));
    }

    /** The inline "open MiniPolya" button, or none when MINIAPP_URL is missing or not https. */
    Map<String, Object> openButton(String language, String startParam) {
        String url = miniAppUrl(startParam);
        if (url == null) {
            log.warn("[telegram] MINIAPP_URL is missing or not https: no open button");
            return null;
        }
        return TelegramKeyboards.inline(List.of(TelegramKeyboards.webAppButton(texts.get(language, "button.open"), url)));
    }

    /**
     * MINIAPP_URL, with {@code startapp=<param>} added when /start carried a deep link: a
     * web_app button gets no start_param from Telegram, so the Mini App reads it from its URL.
     * Null when MINIAPP_URL cannot be used for a web_app button.
     */
    String miniAppUrl(String startParam) {
        String base = appProperties.getBot().getMiniappUrl();
        if (!MiniAppUrl.usable(base)) {
            return null;
        }
        base = base.trim();
        if (startParam == null) {
            return base;
        }
        return base + (base.contains("?") ? "&" : "?") + "startapp=" + startParam;
    }

    /** The user's own first name when they set one, else Telegram's, else their display name. */
    private static String firstName(User user, JsonNode from) {
        if (user.getFirstName() != null && !user.getFirstName().isBlank()) {
            return user.getFirstName();
        }
        String telegram = from.path("first_name").asString("").trim();
        return telegram.isEmpty() ? user.getName() : telegram;
    }

    private static TelegramUserData userData(JsonNode from) {
        return new TelegramUserData(
                from.path("id").asLong(),
                textOrNull(from, "first_name"),
                textOrNull(from, "last_name"),
                textOrNull(from, "username"),
                textOrNull(from, "language_code"));
    }

    private static String textOrNull(JsonNode node, String field) {
        String value = node.path(field).asString("");
        return value.isEmpty() ? null : value;
    }

    /**
     * The language of /start and /start share_phone: the saved one when the user chose it
     * themselves (/language, or Til in the Mini App); otherwise — a brand-new user, or one who
     * never chose — the Telegram app's language_code.
     */
    static String startLanguage(User user, JsonNode from) {
        return user.getLanguageChosenAt() != null ? BotTexts.language(user.getLanguage()) : telegramLanguage(from);
    }

    /**
     * The user's Telegram language as one of uz / ru / en: {@code language_code} ("ru",
     * "en-US", "uz") cut to its first part; anything else, or none, is Uzbek.
     */
    static String telegramLanguage(JsonNode from) {
        String code = from.path("language_code").asString("").trim().toLowerCase();
        int cut = code.indexOf('-') >= 0 ? code.indexOf('-') : code.indexOf('_');
        return BotTexts.language(cut >= 0 ? code.substring(0, cut) : code);
    }

    /** "start" for "/start", "/start payload" and "/start@MiniPolyaBot"; null when not a command. */
    static String command(String text) {
        if (!text.startsWith("/")) {
            return null;
        }
        String first = text.split("\\s+", 2)[0].substring(1);
        int at = first.indexOf('@');
        return (at >= 0 ? first.substring(0, at) : first).toLowerCase();
    }

    /** What follows the command, e.g. the deep-link payload of "/start game_42"; null when none. */
    static String argument(String text) {
        String[] parts = text.split("\\s+", 2);
        return parts.length < 2 || parts[1].isBlank() ? null : parts[1].trim();
    }
}
