# Phone flow — manual test checklist

> Part of the MiniPolya CLAUDE.md doc set. How the flow works: `users-and-auth.md`, "The
> phone", and `telegram-bot.md`. The Mini App side: `../minipolyaFrontend/CLAUDE.md`, "The
> phone". Unit and integration tests cover the logic; this list is for real Telegram clients.

## Before you start

- **Use the server bot as it runs (polling or webhook) — never start a second poller** with
  the same token: polling deletes the webhook and two pollers steal each other's updates.
  For a local run use a **separate test bot** (`BOT_TOKEN` of a test bot,
  `TELEGRAM_BOT_MODE=polling`, `dev` profile) and point the Mini App at it.
- `VITE_TELEGRAM_BOT_USERNAME` must be set in the Mini App build (the "Botga oʻtish" button
  and the `?start=share_phone` link need it); `VITE_TELEGRAM_SUPPORT_USERNAME` for the
  support button.
- Three accounts help: **A** with no phone, **B** with a phone already (from before changeset
  058, so it counts as verified), **C** to own a phone A will try to take.
- To reset A: `UPDATE users SET phone = NULL, phone_verified_at = NULL WHERE telegram_id = …;`
- Watch the server log while testing: phones must only ever appear masked
  (`+998 91 *** ** 43`), never in full.

Write the result next to each line (✅ / ❌ + what happened), with the client and version.

## 1. The bot

- [ ] A: `/start` → one message: the banner, a short welcome in A's language, the button
      "⚽ Ilovani ochish". **No** phone request, no reply keyboard.
- [ ] A: any other text → "Maydon tanlash va band qilish uchun ilovani oching 👇" + the button.
- [ ] A: `t.me/<bot>?start=share_phone` → "Bron qilish uchun telefon raqamingiz kerak…" with
      the one-time keyboard "📱 Raqamni ulashish".
- [ ] A presses it → "✅ Rahmat! Raqamingiz saqlandi: +998 .. *** ** ..", the keyboard
      disappears, then "Ilovaga qayting 👇" with the open button.
- [ ] **Forwarded contact**: forward someone else's contact card to the bot (attach →
      Contact → pick another person) → "Faqat oʻz raqamingizni ulashing", nothing saved.
- [ ] Change the language with `/language` → the next `/start` is in the new language.
- [ ] B: `/start` → the same single welcome (nothing about the phone).

## 2. The Mini App on a real phone (Telegram for Android and iOS)

- [ ] A opens the app from the bot's button: home, stadium pages and availability work;
      **nothing asks for the phone** while browsing. Adding a card works without a phone.
- [ ] A, checkout: a blue note "Bron uchun raqamingiz kerak. Maydon egasi siz bilan
      bogʻlanadi." and the main button "Raqamni ulashish va davom etish".
- [ ] Tap it → Telegram's own popup. **Share** → "Raqam tasdiqlanmoqda…" → within a few
      seconds the sheet closes and the payment starts by itself with the **same hour,
      payment option and card**. The bot chat shows the contact and "Rahmat!".
- [ ] Reset A. **Cancel, then Share**: Cancel → "Raqamsiz bron qilib boʻlmaydi" with
      Qayta urinish / Botda ulashish / Keyinroq → "Qayta urinish" → popup again → Share →
      the booking goes through.
- [ ] Reset A. Cancel → "Keyinroq" → the sheet closes, A is still on the checkout, nothing
      was charged; the button works again.
- [ ] Reset A. Cancel → "Botda ulashish" → the bot chat opens with the share keyboard →
      share → back to the app → it notices at once (no tap needed) and the booking runs.
- [ ] Double-tap the main button quickly → only **one** Telegram popup.
- [ ] Turn on airplane mode right after sharing → "Internet aloqasi yoʻq" → turn it off →
      "Qayta urinish" → continues.
- [ ] Team game: A (team leader, no phone) creates a team game → the intro sheet, then the
      same flow, then the game is created. Reset; A joins a challenge → the same.
- [ ] Owner wizard: A (no phone) fills "Maydon qoʻshish" and submits → the flow, then the
      stadium is submitted.
- [ ] **Phone in use**: C has number N. A shares N → "Bu raqam boshqa hisobga ulangan" with
      the support button; A's and C's rows unchanged; the bot also says the number is
      linked to another account.
- [ ] Profil → Telefon raqam: masked number, "Telegram orqali tasdiqlangan", no text field.
      "Raqamni yangilash" → share a **different** number (a second SIM) → "Raqam yangilandi"
      and the new masked number.
- [ ] B (phone from before): books straight away, never sees any of this.
- [ ] Light and dark theme: every sheet readable, buttons at least 44 px, no text cut off
      on a narrow phone.

## 3. Telegram Desktop and Telegram Web

- [ ] Telegram Desktop (Windows/macOS): the same checkout flow; the popup is Telegram's
      desktop dialog; Share → resumes.
- [ ] Telegram Web (web.telegram.org /k and /a): the same. If the client is older than
      Bot API 6.9 or has no `requestContact`, the app goes straight to "Raqam hali
      kelmadi" → "Botga oʻtish" opens the bot → share there → come back → continues.
- [ ] On a client that shares but whose contact the bot never receives (wait 15 s):
      "Raqam hali kelmadi" with the blocked-bot hint; "Tekshirish" looks again.

## 4. A user who never pressed /start

- [ ] Brand-new account D opens the Mini App from a link (not the bot chat) → books →
      Share in the popup → the contact lands in a bot chat D never started; the bot saves
      it and answers there; the app continues. D's user row has `phone_verified_at` set.
- [ ] Brand-new account E: first ever action is sharing the contact in the bot
      (`?start=share_phone`) → then opens the Mini App → E is signed in with the phone
      already verified (same row, no second account).

## 5. Server bot (polling) and the logs

- [ ] On the server whose bot is polling: share from the app → the update shows in the log
      as `update_id=… type=message user=…` and `saved phone +998 .. *** ** ..`.
- [ ] `grep -E '998[0-9]{9}'` over the server log for the test period finds **nothing**.
- [ ] Admin panel → Jurnal: `PHONE_SHARED_VIA_BOT` / `PHONE_SHARED_IN_MINIAPP` entries show
      "Telefon oʻzgardi", never the number.
