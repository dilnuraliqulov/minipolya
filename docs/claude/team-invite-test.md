# Team invite links — manual test list

> Part of the MiniPolya CLAUDE.md doc set. How invites work: `teams.md`, "Members and
> invites". Unit and integration tests cover the rules; this list is for real Telegram.

Two real Telegram accounts: **L** (leads a team) and **F** (a friend, no phone shared, ideally
never opened MiniPolya). Use the server bot as it runs — never a second poller with the same
token. `VITE_TELEGRAM_BOT_USERNAME` and `VITE_TELEGRAM_APP_NAME` must be set in the build.

Write ✅ / ❌ and what happened next to each line, with the client and version.

## Share and join

- [ ] L: Jamoam → "Doʻstlarni taklif qilish" → the sheet shows the link
      `https://t.me/<bot>/<app>?startapp=team_…`.
- [ ] L: "Telegramda ulashish" → Telegram's share sheet with "⚽ «<team>» jamoasiga
      qoʻshiling! MiniPolyaʼda birga oʻynaymiz." → send it to F in a private chat.
- [ ] F: tap the link in the chat → the Mini App opens straight on "Jamoaga qoʻshilish":
      initials, name, level, member count, "Sardor: <L's first name>". No phone is asked.
- [ ] F: "Jamoaga qoʻshilish" → "Siz «<team>» jamoasidasiz" → "Jamoani ochish" → the team.
- [ ] L: the bot writes "<F's first name> jamoangizga qoʻshildi"; Profil → Bildirishnomalar
      has it too and opens the team.
- [ ] F: close the app and open it from the menu button → home, **no** join screen.
- [ ] F: tap the same link again → "Siz allaqachon bu jamoadasiz" + "Jamoani ochish".
- [ ] L: tap their own link → the team page, not a join screen.

## Copy, QR, members sharing

- [ ] L: "Havolani nusxalash" → "Nusxalandi"; paste it in another chat — the same link.
- [ ] L: "QR kodni koʻrsatish" → F scans it with the phone camera → Telegram opens the
      Mini App on the join screen. Try it in light **and** dark theme.
- [ ] L: turn on "Aʼzolar ham taklif qila oladi" → F (now a member) sees "Doʻstlarni taklif
      qilish", can share and copy, but has no "Havolani yangilash" and no switch.

## Revoke

- [ ] L: "Havolani yangilash" → the confirm says the old link stops working → "Ha, yangilash".
- [ ] A third account (or F after leaving the team) taps the **old** link → "Bu havola endi
      ishlamaydi. Jamoa sardoridan yangisini soʻrang." + "Bosh sahifa".
- [ ] The new link works.

## Bot fallback and errors

- [ ] Open `t.me/<bot>?start=team_<code>` → the bot names the team with "⚽ Jamoaga
      qoʻshilish" → the Mini App opens on the same join screen.
- [ ] The same with an old code → "Bu havola endi ishlamaydi…" and the open button.
- [ ] Airplane mode on the join screen → "Internet aloqasi yoʻq" → back online →
      "Qayta urinish" works.
- [ ] Server log: joins and refusals appear as `[invite] …` lines **without** any code;
      `grep` the log for the code you shared — nothing.
- [ ] Admin → Jurnal: `TEAM_INVITE_REGENERATED`, `TEAM_JOINED_BY_INVITE` (and
      `TEAM_INVITE_SHARING_CHANGED` if you toggled it), never the code.
