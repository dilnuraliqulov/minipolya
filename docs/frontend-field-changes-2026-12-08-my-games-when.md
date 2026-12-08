# Frontend field changes — 2026-12-08: my games split by `when`

- `GET /api/games/my` takes `?when=upcoming|past`, the same split as `GET /api/bookings`
  (R29):
  - `upcoming` — games starting now or later that are still to be played (not `completed`,
    not `cancelled*`), soonest first;
  - `past` — games that started already, or are `completed` / `cancelled*`, newest first;
  - absent — every game, latest start first, as before;
  - any other value — 400 `"Invalid when"`.
- No response field changed; paging (`page`, `size`) is as before.
- `GameResponse` adds `stadiumDistrict` and `stadiumFormat` (wherever it is returned) and,
  on `GET /api/games/my` only, `stadiumCoverPhotoUrl` (the cover photo, relative like every
  upload; absent without photos) — the same three fields as `BookingResponse` (R31), so a
  game card can look like a booking card.
- Games now reach `completed`: every 15 minutes a confirmed game whose hour has ended becomes
  `completed` (`GameCompletionJob`, like the bookings' `BookingCompletionJob`), audited as the
  new system action `GAME_COMPLETED` (`status` confirmed → completed). A completed game's chat
  is closed (chat needs `confirmed`); the owner's cash / not-paid marks still accept it.
