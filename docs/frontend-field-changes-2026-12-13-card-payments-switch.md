# Frontend field changes — 2026-12-13: card-payment switch and owner readiness

## New: `GET /api/config` (public, no sign-in)

```json
{ "success": true, "data": { "cardPaymentsEnabled": false }, "message": null }
```

- `cardPaymentsEnabled` — **false**: no card payment and no card binding can start. The Mini
  App should read it on start (and after a `CARD_PAYMENTS_DISABLED` answer) and then hide or
  disable "Karta bilan toʻlash", "Karta qoʻshish", team-game create/join and "Qolganini
  toʻlash". Browsing, the schedule, availability, quotes, cancellations and refunds are
  unaffected.
- It starts **false** on every database (changeset 066) and stays false on production until
  fiscal receipts are verified with ATMOS. Staging must be switched on by an admin.

## New error codes (HTTP 409, the usual envelope with `code`)

| `code` | When | `message` (in the user's saved language, uz / ru / en) |
|---|---|---|
| `CARD_PAYMENTS_DISABLED` | the switch is off | uz "Karta orqali toʻlov hozircha oʻchirilgan. Keyinroq urinib koʻring" · ru "Оплата картой временно отключена. Попробуйте позже" · en "Card payments are switched off for now. Please try again later" |
| `OWNER_NOT_READY` | the stadium's owner cannot receive card payouts (legal details incomplete, or the ATMOS contract moved back to pending) | uz "Bu maydon hozircha karta orqali toʻlov qabul qila olmaydi. Keyinroq urinib koʻring" · ru "Эта площадка пока не может принимать оплату картой. Попробуйте позже" · en "This pitch cannot take card payments yet. Please try again later" |

```json
{ "success": false, "data": null, "message": "Karta orqali toʻlov hozircha oʻchirilgan. Keyinroq urinib koʻring", "code": "CARD_PAYMENTS_DISABLED" }
```

Both are answered **before** anything is written or the provider is called: no pending
booking, no game, no hold, no payment row is left behind, and the card is never touched.
Neither is ever a 502. Show the message as is (or map the code to your own text).

Endpoints that can answer them:

| Endpoint | `CARD_PAYMENTS_DISABLED` | `OWNER_NOT_READY` |
|---|---|---|
| `POST /api/bookings` | ✓ | ✓ |
| `POST /api/bookings/{id}/pay` | ✓ | ✓ |
| `POST /api/bookings/{id}/pay-remainder` | ✓ | ✓ |
| `POST /api/games` (`team_vs_team`) | ✓ | ✓ |
| `POST /api/games/{id}/join` (team game) | ✓ | ✓ |
| `POST /api/games/{id}/pay-remainder` | ✓ | ✓ |
| `POST /api/games/{id}/pay` (casual share) | ✓ | ✓ |
| `POST /api/cards`, `POST /api/cards/resend`, `POST /api/cards/confirm` | ✓ | — |

Order of checks is unchanged before them (e.g. `PHONE_REQUIRED`, `OWN_STADIUM`, a card that is
not yours) — these come after.

**Still works with the switch off**: the owner's walk-in bookings
(`POST /api/owner/stadiums/{id}/bookings`), cash and "not paid" marks, every cancellation and
its refund / hold release, and payments already in progress (they finish on their own).

## Admin panel

- `GET /api/admin/settings` and `PUT /api/admin/settings` carry **`cardPaymentsEnabled`**
  (boolean; send it in the PUT to change it, like any other setting).
- New: `GET /api/admin/settings/card-payments` → `{ "cardPaymentsEnabled": bool }`;
  `PUT /api/admin/settings/card-payments` with `{ "enabled": true|false }` (required) →
  the whole settings row, message "Card payments enabled" / "Card payments disabled".
  Admin only (403 otherwise). Audited as `SETTINGS_CHANGED`, field `cardPaymentsEnabled`.
  Suggested UI: a toggle in Sozlamalar, with a confirmation when turning it on.
- `GET /api/admin/users/{id}/legal-details` adds **`payoutReady`** (boolean): legal type, a
  valid tax id (9 digits; 14 for self-employed), a signed contract and a recipient id — all
  present.
- `GET /api/admin/stadiums` rows and `GET /api/admin/stadiums/{id}` add
  **`ownerPayoutReady`** (boolean). False means the stadium cannot be approved and its card
  payments answer `OWNER_NOT_READY`. Show it next to `ownerContractStatus` (e.g. "signed, but
  tax id missing").
- Approving a stadium whose owner is not payout-ready answers 400 with the new message
  **"The owner cannot receive payouts yet: legal form, a valid tax id and a signed ATMOS
  contract are required"** (was "The owner's ATMOS contract is not signed").
