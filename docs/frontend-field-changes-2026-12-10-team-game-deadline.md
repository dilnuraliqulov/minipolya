# Frontend field changes — 2026-12-10: no team game after the opponent deadline

- `POST /api/games` (`team_vs_team`) and `GET /api/stadiums/{id}/team-game-quote` now answer
  **400 `"O'yin boshlanishiga 3 soatdan kam qoldi, raqib qidirib bo'lmaydi"`** once the hour's
  opponent deadline (`app.game.opponent-deadline-hours`, 3 h before kick-off) has passed. That
  is the moment joining is already refused (`"... qo'shilib bo'lmaydi"`). Before, such a game
  was created and its team's money held, and `GameTimeoutJob` ended it within the minute
  (`cancelled_not_filled`, money back). Nothing is held when it is refused.
- `GET /api/stadiums/{id}/availability`: each **free** slot past its opponent deadline carries
  `teamGameTooLate: true`. The slot can still be booked as an ordinary booking; only a team
  game looking for an opponent can no longer be created on it. Absent otherwise (also on
  slots that are not free).
- The Mini App turns "Raqib jamoa topaman" off on such a slot and maps the new 400 to its own
  text; it never counts the three hours itself.

# Bot messages (no API change)

- "Bron tasdiqlandi" and "Bron bekor qilindi" have a new layout: the stadium and its district,
  the date and the hours each on their own line, then the payment (paid, still to pay, total,
  how to pay the rest; or, on a late cancellation, why nothing comes back). New keys
  `notice.confirmed.*` and `notice.cancelled.*` in `telegram/bot_{uz,ru,en}.properties`.

## Follow-ups (`8395179`, `e51a6f5`, `d328ebc`)

- **`TeamDetailResponse.gamesPlayed`** now counts `completed` games as well as `confirmed`
  ones whose hour has started. `GameCompletionJob` marks played games `completed`, and the
  old count dropped them, so a team's figure fell back to zero. No field changed.
- **`GameCompletionJob`** completes games with one conditional update (`status =
  'confirmed'` only), so a game cancelled at the same moment stays cancelled. No field
  changed.
- **Bot, "Bron bekor qilindi":** a cancellation inside the free window whose refund has not
  come back yet (refused by the provider and sent for review, or still settling) no longer
  gets the late-cancellation text. It gets `notice.cancelled.refund_pending` (uz/ru/en):
  the refund is due but not confirmed. Nothing changed in the API.

