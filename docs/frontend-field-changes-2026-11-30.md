# API changes for the frontend (2026-11-30)

No field was added or removed. One error gained a `code`, one message changed, and one more
card prefix is accepted.

## 1. Booking your own stadium: 403 `OWN_STADIUM`

`POST /api/bookings` by the stadium's own owner was a bare 403 with English prose, which the
Mini App showed as "Bu amalga ruxsatingiz yoʻq" — the staging "no permission on Toʻlash"
report. The rule itself is unchanged (an owner takes their own pitch with a manual booking),
but the answer now says which 403 it is:

```json
{
  "success": false,
  "data": null,
  "code": "OWN_STADIUM",
  "message": "Bu sizning maydoningiz. Uni band qilish uchun ega rejimida qoʻlda bron qoʻshing"
}
```

It is still thrown before any booking row exists or the provider is called. The Mini App can
also tell before checkout: `StadiumDetailResponse.ownerId` equals the signed-in user's id.

## 2. Cards: 5614 is Uzcard, and one message for "not supported"

- `POST /api/cards` now binds **16-digit numbers starting 8600 or 5614 (Uzcard) or 9860
  (Humo)** — `provider/CardMask` is the one rule. `cardType` is `uzcard` for 5614 cards.
  The ATMOS sandbox card is `5614 6887 1537 8807`, `03/29`.
- Anything else is refused **before ATMOS is asked**: 400 `CARD_NOT_SUPPORTED`, message now
  `"Bu turdagi karta qoʻllab-quvvatlanmaydi"` (was `"Faqat Uzcard va Humo kartalari qabul
  qilinadi"`). The same code and message come back when ATMOS itself refuses the number.

## 3. Server-side only

- Every 403 is logged as `403 Forbidden: <METHOD> <path> userId=<uuid|anonymous>` — no query
  string, header, token or body (`config/ForbiddenLogFilter`).
- `deploy/Caddyfile` writes a JSON access log (method, path without the query string,
  status; request and response headers dropped): `docker compose logs caddy`.
