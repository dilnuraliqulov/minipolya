# Telegram bot

> Part of the MiniPolya CLAUDE.md doc set. **Read this before touching the bot: webhook/polling, the conversation, bot texts or the banner.**
> The hard rules stay in `CLAUDE.md`. A quoted cross-reference (`see "X"`) may point at a
> section in another file in this folder — the map is [README.md](README.md).

## Telegram bot

What a user sees in the chat before and after Start, and the buttons that open the Mini
App. Code in `telegram/`; messages go out through `service/TelegramBotService` (also used
by `NotificationService`), which calls the Bot API through `telegram/TelegramApi`.
`NotificationService` saves and sends every notification **after the business transaction
commits**, in a transaction of its own (at once when there is none): nothing is sent for work
that rolled back, a failure is logged and never fails the request, and no second database
connection is taken while row locks are held.

## Receiving updates

- **webhook** (production, `TELEGRAM_BOT_MODE=webhook`, the default): Telegram calls
  `POST /webhooks/telegram` (public, no JWT). `X-Telegram-Bot-Api-Secret-Token` must equal
  `TELEGRAM_WEBHOOK_SECRET` (constant-time); otherwise **403**, and with no secret set every
  call is 403. Register it with `setWebhook … secret_token=` — on the prod server
  `deploy/set-telegram-webhook.sh` does it once (see [environments.md](environments.md)); the
  backend itself only reads `getWebhookInfo`, it never sets the webhook.
- **polling** (`TELEGRAM_BOT_MODE=polling`, **`dev` or `staging` only**): `TelegramPolling`
  (`@Profile("dev | staging")`) calls `deleteWebhook`, then loops on `getUpdates`.
  `TelegramBotModeGuard` refuses to start with polling under any other profile — so never in
  prod — or with any other mode value. `TelegramReceiveMode` refuses to start when the mode
  is polling but no poller bean exists (the bot would send but silently receive nothing), or
  webhook with a poller. A failed `getUpdates` is a WARN with a doubling pause (1 s … 60 s);
  a 409 Conflict deletes the webhook again before retrying. Use a separate test bot: polling
  deletes that bot's webhook, and two processes must never poll the same bot.
- **Startup log**: `[telegram] mode=polling, poller started` (or why not: bot not active), or
  `[telegram] mode=webhook, webhook url host=<host>` from `getWebhookInfo` (a WARN when no
  webhook is set). Never the token, never more of the URL than its host.
- Both hand each update to **`TelegramUpdateHandler`**, the one handler. It first claims the
  `update_id` in `telegram_processed_updates` (`INSERT … ON CONFLICT DO NOTHING`, its own
  transaction): a redelivered update never runs twice. A failure while handling is logged
  and not retried (the webhook still answers 200, or Telegram resends forever).
  `TelegramUpdateCleanupJob` forgets ids older than a week. Only private chats are answered.
- **Logging**: only `update_id`, the update type and the Telegram user id — never message
  text, a contact or a phone number; a phone that must be mentioned is masked
  (`PhoneMask`: `+998 90 *** ** 58`). Of an unexpected exception only the class is logged.
  The bot token is part of every API URL, so `TelegramApi` never lets a URL reach a log.
- `app.bot.enabled=false` (or no `BOT_TOKEN`) switches every Bot API call off. `@DatabaseTest`
  sets it, so tests never message real chats with the token from `.env`.

## Bot profile, set on startup

`TelegramBotSetup` runs in the background after startup (`app.bot.setup-on-startup`,
default true): `setMyDescription` (the text before Start), `setMyShortDescription` and
`setMyCommands` (`/start`, `/help`, `/language`) for **uz with no `language_code`** (the
default for everyone) and for `ru` and `en`, plus the default `setChatMenuButton`
(`web_app`, text "Stadionlar", `MINIAPP_URL`). Each value is **read first** (`getMy…`,
`getChatMenuButton`) and set only when it differs, so a restart changes nothing at
Telegram. A failure is logged and never stops the application.

## The conversation (`TelegramBotFlow`)

Every user is found or created by **`AuthService.findOrCreateFromTelegram`** — the one
place a Telegram user is created, shared with the Mini App sign-in (a new user: name and first
name from Telegram, language uz; an existing user without a first name gets Telegram's). Every message except /start is in the user's saved `user.language` (see below).

- **Blocked** user: only "Hisobingiz bloklangan." plus the support contact, for any message
  or button.
- **The bot never insists on the phone.** The Mini App asks for it at the moment an action
  needs it (see `users-and-auth.md`, "The phone").
- **`/start`** (and `/start share_phone`) speaks the user's **saved language when they chose
  it themselves** (`users.language_chosen_at`, set by `/language` and by Til in the Mini App —
  any `PATCH /api/users/me` with `language`, even the one already saved). Otherwise — a
  brand-new user, or one who never chose — it speaks the **Telegram app's language**:
  `from.language_code` cut to its first part (`en-US` → `en`), uz / ru / en, anything else or
  none → Uzbek. Every other message uses the saved `user.language`. Changeset 060 backfills
  the marker for users whose language is not the default `uz` or who have an audited
  language change; someone who once picked `uz` without it changing anything left no trace
  and counts as never having chosen.
- **`/start`**: one message, phone or not — the banner photo with a short welcome (what
  MiniPolya does) and the inline `web_app` button "⚽ Ilovani ochish" (with the deep link, if
  any). The first name is HTML-escaped.
- **`/start share_phone`** (`t.me/{bot}?start=share_phone`, the Mini App's fallback): "Bron
  qilish uchun telefon raqamingiz kerak…" with a one-button reply keyboard, "📱 Raqamni
  ulashish" (`request_contact`, resized, one-time, placeholder) — also for a user who already
  has a phone (that is how it is updated).
- **`/start team_<code>`** (a team invite opened in the bot chat): the team's name and a
  `web_app` button "⚽ Jamoaga qoʻshilish" that opens the Mini App on the same join screen;
  an unknown or renewed code says the link no longer works. Rate-limited with the Mini App's
  invite look-ups; the code is never logged. See `teams.md`.
- **Deep links**: `/start <payload>` (e.g. `game_<id>` from an invite,
  `t.me/{bot}?start=game_{id}`) — if it is a valid start parameter (`[A-Za-z0-9_-]{1,64}`,
  `StartPayloads.valid`), the open button goes to `MINIAPP_URL?startapp=<payload>`. A
  `web_app` button gives the Mini App no `start_param`, so **the Mini App reads `startapp`
  from its own URL**.
- **The contact** — from that keyboard, or from the Mini App's `requestContact` (Telegram
  posts it into this chat as a contact message, even for a user who never pressed /start; the
  user row then already exists from the Mini App sign-in, or is created here and found by the
  first sign-in): accepted only if `contact.user_id == from.id` (a forwarded or someone
  else's contact gets "Faqat oʻz raqamingizni ulashing…" with the keyboard again); normalised
  to `+998XXXXXXXXX`, any other country refused; a phone another account has is **never
  overwritten or merged** ("Bu raqam boshqa hisobga ulangan." + support, a masked warning in
  the log). Saved verified by `UserService.saveVerifiedPhone` (audit `PHONE_SHARED_VIA_BOT`),
  replacing an older phone (logged `phone confirmed via polling/bot (client …)`, see
  `users-and-auth.md`), then two messages: "✅ Rahmat! Raqamingiz saqlandi: +998 91 *** **
  43" with the keyboard removed, and "Ilovaga qayting 👇" with the open button.
- Any other text: "Maydon tanlash va band qilish uchun ilovani oching 👇" with the open button.
- **`/help`**: the three steps, the cancellation rule in one line, the support contact
  (when `SUPPORT_USERNAME` is set) and the open button.
- **`/language`**: inline buttons "🇺🇿 Oʻzbekcha", "🇷🇺 Русский", "🇬🇧 English"
  (`lang:uz|ru|en`). The choice is saved through `UserService.updateProfile` — the same
  `user.language` the Mini App uses, audited `PROFILE_UPDATED` — and the message is edited
  to confirm it.
- With `MINIAPP_URL` missing or not https (Telegram refuses such a `web_app` button) the open
  buttons are left out and the texts still go out; `TelegramBotModeGuard` logs a warning at
  startup (under `prod` it refuses to start).

## Texts and the banner

- **All bot texts** live in `src/main/resources/telegram/bot_uz.properties` (the default and
  the fallback), `bot_ru` and `bot_en`, read as UTF-8 by `BotTexts`. `{name}` placeholders
  are replaced literally (no MessageFormat, so apostrophes stay). `BotTextsTest` checks the
  three have the same keys and fit Telegram's limits. Don't put a bot text in Java.
- The banner is `src/main/resources/telegram/banner.png` (1280×640; the current one is a
  placeholder). It is uploaded on first use; Telegram's file_id is kept in
  `telegram_bot_values` (`banner_file_id`) tied to the image's hash, so replacing the PNG
  uploads the new one once. If Telegram refuses the photo, the caption goes out as text.

