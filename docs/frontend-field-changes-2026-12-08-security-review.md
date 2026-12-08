# Frontend field changes — 2026-12-08: security review

No field is renamed or removed. New answers a client may now see:

- **409 `PAYMENT_IN_PROGRESS`** ("A payment for this is already being processed") can now come
  from `POST /api/bookings/{id}/pay`, `POST /api/bookings/{id}/pay-remainder`,
  `POST /api/games/{id}/pay` and `POST /api/games/{id}/pay-remainder`: a second tap while the
  first is on its way. Show "your payment is being processed" and refresh; do not retry
  automatically. (Team-game create and join are refused earlier, as below.)
  The same 409 also answers any request that waited more than 5 s for a row another request
  is working on (a lock timeout) — before, such a request could end in a 500.
- **409 `TEAM_ALREADY_PLAYING`** from
  `POST /api/games` (type `team_vs_team`) and `POST /api/games/{id}/join` when the team is
  already in, or joining, a waiting or confirmed game at an overlapping hour, at any stadium.
  `message` is in the leader's language (`users.language`): uz "Jamoangizning bu vaqtda boshqa
  oʻyini bor", ru "У вашей команды в это время уже есть другая игра", en "Your team already has
  another game at this time".
- **401 on sign-in** (`POST /api/auth/telegram`) when the Mini App's `initData` is older than
  24 hours or dated in the future: "Telegram initData has expired; reopen the Mini App". The
  client should ask the user to reopen the Mini App (Telegram signs fresh `initData` on open).
- **Roles follow the account at once**: an admin or owner whose role is taken away loses it on
  the next request (403), not when the token expires.
- **Notifications arrive after the action is saved**: an in-app notification and its Telegram
  message are written once the request's transaction commits, and never for an action that
  failed. A client polling `/api/notifications` right after a 200 may see it a moment later.
