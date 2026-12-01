# API changes for the frontend (2026-11-30): the service-fee model

The player price is no longer grossed up or rounded: **the owner's price is shown exactly as
set**, and the platform's money is a **separate fee on top** — S per ordinary booking, F per
team. Every amount below is tiyin. Read with `docs/claude/pricing.md`.

## Changed meaning (same field, new value)

| Where | Field | Before | Now |
|---|---|---|---|
| stadium list / detail, slot, pricing rule (player) | `pricePerHour` | grossed up and rounded (200 000 → 205 000) | the owner's price as set (200 000) |
| stadium detail (player) | `minBookingAmount` | `playerAmount(M)` (55 000) | M as is (50 000), the fee inside it |
| slot | `depositAmount` | `min(playerAmount(M), D)` | **M** — what `MINIMUM` charges; absent unless `S < M < P + S` |
| slot | `remainderAmount` | `pricePerHour − depositAmount` | `totalAmount − depositAmount` = `P − (M − S)` |
| booking (every view) | `price` | D | **P + S** on a new booking (old bookings: as stored) |
| owner stadium / rule | `playerPrice` | grossed up | equal to `pricePerHour` |
| team quote, team, challenge | `amount`, `price`, `amountToPayNow`, `fullAmount`, `remainderAmount` | 55 000 / 130 000 / 75 000 | **50 000 / 125 000 / 75 000** (P 200 000, M 50 000, F 25 000) |
| admin payment | `platformNet` | exactly F | F less ATMOS's rate on it (24 625 of 25 000) |

## New fields

| Where | Field | Meaning |
|---|---|---|
| availability slot (free) | `serviceFee` | S in force now |
| | `totalAmount` | `pricePerHour + serviceFee` — what `FULL` charges |
| | `minimumUnavailableReason` | `minimum_not_above_fee` / `minimum_not_below_full`, when only full is offered |
| booking (every view; service-fee bookings only) | `pitchPrice` | P, the owner's price as set |
| | `serviceFee` | S frozen on the booking; `price = pitchPrice + serviceFee` |
| booking (every view) | `ofdUrl` | the fiscal receipt link of the latest kept card payment, when ATMOS sent one |
| team quote (`team-game-quote`, `join-quote`) | `pitchShare`, `serviceFee`, `totalAmount` | P/2, F, P/2 + F |
| | `minimumUnavailableReason` | as on the slot |
| `GameDetailResponse.teams[]` (service-fee teams only) | `pitchShare`, `serviceFee`, `totalAmount` | the team's breakdown; `totalAmount = price + remainderAmount` |
| | `ofdUrl` | the team's latest receipt link |
| owner stadium list / detail, owner pricing rules | `ownerReceives` | the owner's price after ATMOS's fee on it (197 000 for 200 000) |
| admin payment | `ownerAtmosFee`, `platformAtmosFee` | ATMOS's take of each part (`ownerAmount − ownerNet`, `platformAmount − platformNet`) |
| | `teamPaymentOption` | `minimum` / `full` of the payment's team (absent on older teams) |
| `GET/PUT /api/admin/settings` | `bookingServiceFee` | S, "Xizmat haqi (oddiy bron)"; whole so'm, 0–100 000 so'm |

## Removed

- `paymentRoundingStep` from `GET/PUT /api/admin/settings` (a sent value is ignored). Old audit
  entries may still name it.

## New endpoint

`POST /api/admin/settings/preview` — admins only (403 otherwise), the `PUT`'s body, writes
nothing. Answers `bookingServiceFee`, `teamGamePlatformFee`, `defaultMinBookingAmount` (the
values after the change), `examplePitchPrice` (20 000 000), `exampleBookingTotal`,
`exampleTeamShare`, `exampleTeamTotal`, `defaultMinimumHiddenForBookings`,
`defaultMinimumHiddenForTeams`, and `affectedStadiums[]` (`id`, `name`, `status`,
`minBookingAmount`, `usesDefault`, `bookingMinimumHidden`, `teamMinimumHidden`).

## Changed messages

- `PUT /api/admin/settings`: the T2 refusals ("defaultMinBookingAmount must be more than the team
  game platform fee …", "teamGamePlatformFee must be less than the default minimum …") are
  gone — a fee at or above a minimum is allowed and hides that minimum's option. New:
  "bookingServiceFee must be between 0 and 100 000 so'm", "<fee> must be a whole number of so'm",
  "defaultMinBookingAmount must be more than 0", "defaultMinBookingAmount must be a whole number
  of so'm". The `paymentRoundingStep` range message is gone.
- `PUT /api/admin/stadiums/{id}/booking-terms`: "minBookingAmount must be more than the team game
  platform fee (…)" → **"minBookingAmount must be more than the service fees (…)"** (the higher
  of S and F).
