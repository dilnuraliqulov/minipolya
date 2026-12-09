# Frontend field changes — 2026-12-09: the Telegram profile photo

- `GET /api/users/me` and the sign-in's `user` add **`photoUrl`**: the user's Telegram
  profile photo, an absolute `https://t.me/...` link (`.jpg` or `.svg`). Absent until Telegram
  sends one — show the initials then, and also when the image fails to load.
- It is taken from `photo_url` in the signed `initData` at each Mini App sign-in; only
  `https://t.me/` links are kept. A launch without one keeps the saved link.
- The CSP's `img-src` now allows `https://t.me` and Telegram's CDN it redirects to
  (`https://*.telesco.pe`, `https://*.cdn-telegram.org`) (`deploy/Caddyfile`); the frontend's
  `vite.config.ts` preview headers do the same.
- Migration `063-user-photo-url.sql` adds `users.photo_url VARCHAR(512)`.

## The picture from the Mini App's set

- `GET /api/users/me` and the sign-in's `user` add **`avatar`**: the id of the profile picture
  the user picked from the Mini App's set; absent when none was picked.
- `PATCH /api/users/me` takes **`avatar`**: one of `ball`, `boot`, `gloves`, `trophy`, `jersey`,
  `whistle`, `goal`, `floodlight`, `medal`, `armband`, `corner-flag`, `ball-fire`
  (`ProfileAvatars.IDS`) sets it; `""` clears it (back to the Telegram photo); anything else is
  400 `"avatar must be one of the Mini App's profile pictures"`. Audited in `PROFILE_UPDATED`
  as the field `avatar`.
- Migration `064-user-avatar.sql` adds `users.avatar VARCHAR(32)`; `065-user-avatar-corner-flag.sql`
  clears the retired `armband-amber` (replaced by `corner-flag`).
