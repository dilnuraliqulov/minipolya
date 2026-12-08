# Frontend field changes — 2026-12-08: my games split by `when`

- `GET /api/games/my` takes `?when=upcoming|past`, the same split as `GET /api/bookings`
  (R29):
  - `upcoming` — games starting now or later that are still to be played (not `completed`,
    not `cancelled*`), soonest first;
  - `past` — games that started already, or are `completed` / `cancelled*`, newest first;
  - absent — every game, latest start first, as before;
  - any other value — 400 `"Invalid when"`.
- No response field changed; paging (`page`, `size`) is as before.
