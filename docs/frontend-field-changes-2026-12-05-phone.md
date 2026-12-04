# Frontend field changes — 2026-12-05: phone from Telegram only

The phone is now asked for in the Mini App at the moment an action needs it, and comes only
from the user's own Telegram contact. Details: `docs/claude/users-and-auth.md`, "The phone".

## New

- `UserResponse` (`GET /api/users/me`, sign-in `user`):
  - `phoneVerified: boolean` — always present.
  - `maskedPhone?: string` — `"+998 91 *** ** 43"`, absent without a phone.
- `POST /api/users/me/phone` `{ "contact": "<string Telegram gave requestContact>" }` →
  `UserResponse`. Errors: 409 `PHONE_IN_USE`; 400 `CONTACT_INVALID`, `CONTACT_NOT_OWN`,
  `PHONE_NOT_UZBEK`. Optional fast path; the bot saves the same contact anyway, so polling
  `GET /api/users/me` until `phoneVerified` also works.
- **409 `PHONE_REQUIRED`** on `POST /api/bookings`, `/api/booking-series`, `/api/games`,
  `/api/games/{id}/join`, `/api/owner-applications`, `/api/owner/stadiums` for a user without
  a verified phone. Nothing is written and no card is charged.
- Bot deep link `t.me/<bot>?start=share_phone`: asks for the contact in the chat.

## Changed

- `PATCH /api/users/me` `phone`: only the phone already saved is accepted (no-op); any other
  value is 400 `PHONE_NOT_EDITABLE`. Stop sending a typed phone.
- The phone-taken code is now **`PHONE_IN_USE`** (was `PHONE_TAKEN`); it can no longer come
  from `PATCH /api/users/me`.
- New audit action `PHONE_SHARED_IN_MINIAPP` (admin journal label needed).

## Follow-ups (same day)

- **Changeset 059**: only phones last shared through Telegram stay `phoneVerified`; phones
  typed into the old profile form are `phoneVerified: false` again, so those users go through
  the phone flow once.
- **`X-Telegram-Client: <platform> <version>`** (e.g. `ios 8.0`): send it with
  `POST /api/auth/telegram` and `POST /api/users/me/phone`. Logged only; never required.
  Allowed by CORS.
- The signed contact must be at most **5 minutes** old (was 10).
- **`firstName` is filled from Telegram's `first_name`** at sign-in when the user has none.
  Ask for a first name only when it is still absent.
- **`lastName` is optional**: `PATCH /api/users/me` `{ "lastName": "" }` clears it; `name` is
  then just the first name.
