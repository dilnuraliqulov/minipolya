# Pricing, the service fees and platform settings

> Part of the MiniPolya CLAUDE.md doc set. **Read this before touching any amount a player sees, a service fee, the card fee, the minimum booking amount or platform settings.**
> The hard rules stay in `CLAUDE.md`. A quoted cross-reference (`see "X"`) may point at a
> section in another file in this folder — the map is [README.md](README.md).

## The model in one paragraph (changeset 057)

**The owner's price is shown exactly as set.** 200 000 is shown as 200 000 — no gross-up and
no rounding anywhere. The platform's money is a **separate fee on top**: `S` per ordinary
booking, `F` per team on a team game, both admin settings. The fee is paid as its **own card
split** to the platform's ATMOS recipient; the owner's price is the owner's split. ATMOS takes
its rate (`card_fee_bps`, 1.5 %) from **each** split, so each side bears its own card fee. The
stadium's minimum `M` **includes** the fee. Every fee is **frozen** on the booking, team and
payment row it was charged on: a settings change never touches an existing booking, game,
hold or remainder. All integer tiyin.

This replaced the gross-up model (one player price = `roundUp(ceil(P / (1 − 1.5 %)), step)`,
all of it the owner's) and the team amounts it produced (55 000 / 130 000 are now
50 000 / 125 000).

## Platform Settings

The single-row `platform_settings` table, `GET` / `PUT /api/admin/settings` (admins only, 403
otherwise), plus `POST /api/admin/settings/preview`.

| Setting | API | Default | Meaning |
|---|---|---|---|
| `booking_service_fee` | `bookingServiceFee` | 500 000 tiyin (5 000 so'm; changeset 057) | **S**, "Xizmat haqi (oddiy bron)": added to every ordinary booking |
| `team_game_platform_fee` | `teamGamePlatformFee` | 2 500 000 tiyin (25 000 so'm) | **F**, "Jamoaviy oʻyin xizmat haqi (har bir jamoa)": per team |
| `casual_game_service_fee` | `casualGameServiceFee` | 0 | Per player on a friends game |
| `card_fee_bps` | `cardFeeBps` | 150 (1.5 %) | What ATMOS takes **of each split**; it is *not* added to any price (0–1000) |
| `default_min_booking_amount` | `defaultMinBookingAmount` | 5 000 000 tiyin (50 000 so'm) | **M** of every stadium without its own |
| `card_payments_enabled` | `cardPaymentsEnabled` | **false** (changeset 066) | The card-payment kill switch: false refuses every new card payment and card binding with 409 `CARD_PAYMENTS_DISABLED`; also `PUT /api/admin/settings/card-payments`, and public at `GET /api/config`. See payments.md, "The card-payment switch and the owner gate" |
| `payment_rounding_step` | — | (unused) | **Left in the table, unused** — no code reads it and the API no longer has it. Not dropped, so an application rollback needs no schema rollback. |

- **Validation** (all-or-nothing, nothing is written when one value is refused): `S` and `F`
  whole so'm, 0–10 000 000 tiyin (100 000 so'm) — "bookingServiceFee must be between 0 and
  100 000 so'm", "… must be a whole number of so'm"; default minimum whole so'm and > 0; card
  fee 0–1000 bps. **A fee at or above a minimum is allowed** (the old T2 refusal is gone): that
  minimum's option is then hidden, and the preview says so before the save.
- **Preview** — `POST /api/admin/settings/preview`, the same body as the `PUT`, writes nothing:
  the values after the change, `examplePitchPrice` (200 000 so'm), `exampleBookingTotal`
  (`200 000 + S`), `exampleTeamShare` / `exampleTeamTotal` (`100 000 + F`),
  `defaultMinimumHiddenForBookings` / `…ForTeams`, and `affectedStadiums[]` — every stadium
  whose minimum (own or default) is **above the fee in force and would not be above the new
  one** (`id`, `name`, `status`, `minBookingAmount`, `usesDefault`, `bookingMinimumHidden`,
  `teamMinimumHidden`). The admin panel shows it and asks for confirmation.
- Every change writes one `SETTINGS_CHANGED` audit entry, each changed field with its old and
  new value; the actor and time are the entry's own (see "Audit log").
- A stadium's own minimum (`PUT /api/admin/stadiums/{id}/booking-terms`) must be above both
  fees in force: "minBookingAmount must be more than the service fees (25 000 so'm)".
- The **effective minimum** of a stadium is its own `min_booking_amount`, or the default when it
  has none (`CardPricing.effectiveMinimum`). A minimum at or below a fee is kept as it is; the
  quotes then offer only full payment (the old silent swap to the default is gone).

## Ordinary booking (`util/BookingPaymentQuote`)

P = the hour's owner price (pricing rule or default, promotion applied), S = the fee in force
**now**, frozen on the booking as `bookings.service_fee`. `card_price = P + S`.

| Option | Card charged now | Splits (platform · owner) | Left (all the owner's) |
|---|---|---|---|
| `FULL` | **P + S** | S · P | 0 |
| `MINIMUM` | **M** | S · M − S | **P − (M − S)** — card later or the owner's "Naqd olindi" / "Toʻlanmadi" |

- `MINIMUM` is offered only when **S < M < P + S**; otherwise only `FULL`, and the reason is
  `minimumUnavailableReason`: `minimum_not_above_fee` or `minimum_not_below_full`
  (`util/MinimumReason`). A `MINIMUM` request where none is offered is charged in full.
- The first payment (and its retry after a decline) is split by
  `CardPricing.bookingFirstSplit(booking, amount)`: the booking's **frozen** S to the platform,
  the rest to the owner — two splits, so ATMOS **bulk**. The remainder is `CardFeeSplit.toOwner`
  — one split, ATMOS **single**.
- Recurring-series bookings are created the same way (`P + S`, S frozen).
- Manual (walk-in) bookings: the owner's own price, no fee, cash.

**Acceptance numbers** (P 200 000, M 50 000, S 5 000, 1.5 %): full **205 000** (5 000 +
200 000); minimum **50 000** (5 000 + 45 000), remainder **155 000**. Full booking: owner nets
200 000 − 3 000 = **197 000**, platform 5 000 − 75 = **4 925**, ATMOS 3 075.

## Team vs team (`util/TeamPaymentQuote`, per team)

| Option | Card held / charged | Splits (platform · owner) | Left (all the owner's) |
|---|---|---|---|
| `full` | **P/2 + F** | F · P/2 | 0 |
| `minimum` | **M** | F · M − F | **P/2 − (M − F)** |

- No extra service fee: F is the team's fee. Side B gets the odd tiyin of an odd P.
- `minimum` is offered only when **F < M < P/2 + F** (same reasons as above). Both the creating
  and the joining team choose on their own (`paymentOption`; absent = minimum).
- F is frozen on the team: `fee_amount`, and `service_fee` (changeset 057) marks a team priced
  under this model; `join_price` / `remainder_price` are stored. Teams from before keep their
  grossed-up stored amounts.

**Acceptance numbers** (P 200 000, M 50 000, F 25 000): full **125 000** (25 000 + 100 000);
minimum **50 000** (25 000 + 25 000), remainder **75 000**.

*Why "full only" was so common before:* the stadium's minimum is a whole-booking minimum, and
it is compared with **one team's** share. A 150 000 pitch with a 100 000 minimum has
`M = P/2 + F`, so only full is offered. This is by design; the app now shows the reason.

## The card fee (rule D)

- Every part bears its own fee: `CardFeeSplit.withPlatformFee(amount, fee, bps)` — platform
  split exactly the fee, owner split the rest, `atmosFee = feeOf(owner) + feeOf(platform)` with
  `feeOf(g) = g − floor(g × (10000 − bps) / 10000)`. Stored per payment as
  `card_fee_expected`; ATMOS's reported `commission_value` as `provider_commission`.
- The player pays exactly the amounts above — never the card fee on top. Cash has no fee.
- **Players never see the ATMOS fee.**

## Refunds (rule E)

ATMOS reverses whole transactions only, so a refund returns **everything paid by card in that
transaction, the service fee included** — `PaymentService.refundInFull` reverses every
`success_trans_id` of the payment (both splits of a first payment). The cancellation rules are
unchanged (deadline; owner/admin cancels = full refund).

## Old rows (rule F, step 6)

Bookings, games and payments created before this change keep their stored amounts and are read
as they always were:

- `player_price` bookings with a stored `card_price` (changesets 040–056): read as stored.
- `net` bookings without a card price: converted with `CardPricing.legacyPlayerAmount` — the
  old gross-up at the step that was in force (`LEGACY_ROUNDING_STEP` = 5 000 so'm).
- Teams from before changeset 052: `legacyPlayerAmount(advance + fee)` / `(remainder)`.
- Payments: their stored splits, fee and commission.

`PriceCalculator.legacyPlayerAmount` / `grossUp` exist **only** for that.

## API fields

- **Player**: a stadium's `pricePerHour` / a slot's `pricePerHour` / a pricing rule's
  `pricePerHour` are the owner's price as set; a stadium's `minBookingAmount` the effective M. A
  free slot adds `serviceFee`, `totalAmount` (`pricePerHour + serviceFee`), and either
  `depositAmount` (= M, what `MINIMUM` charges) + `remainderAmount` (`totalAmount − M`), or
  `minimumUnavailableReason`. A booking: `price` (= P + S), and on a service-fee booking
  `pitchPrice` (P) and `serviceFee` (S); `paidAmount`, `remainingAmount`, `ofdUrl` (the receipt
  link when ATMOS sent one). A team quote (`team-game-quote`, `join-quote`): `options[]`
  (`minimum` when offered, `full`), `pitchShare`, `serviceFee`, `totalAmount`,
  `minimumUnavailableReason`, `cancellationDeadline`. A team in `GameDetailResponse.teams`:
  `pitchShare`, `serviceFee`, `totalAmount` (service-fee teams only), `price`,
  `remainderAmount`, `paidAmount`, `remainingAmount`, `ofdUrl`, …
  **`PriceFieldVisibilityTest`** still fails if a player view carries `cardFee`, `atmosFee`,
  `ownerReceives`, `platformAmount`, `ownerAmount`, `commissionPercent`, `feeAmount`,
  `advanceAmount`, … — the breakdown players see is pitch / service fee / total only.
- **Owner**: `pricePerHour` / `minBookingAmount` as set; `playerPrice` (the same, as shown) and
  `ownerReceives` (an hour paid by card, after ATMOS's fee on the owner's part — 197 000 for
  200 000). A booking: `price`, `ownerPrice`, `paidInApp`, `paidInCash`, `remainingAmount`,
  `ownerReceives`, marks. Owners never see the platform's net.
- **Admin**: the owner's view plus `atmosFee`; a payment shows `ownerAmount`, `platformAmount`,
  `ownerNet`, `platformNet`, `atmosFee` (`card_fee_expected`), **`ownerAtmosFee`** and
  **`platformAtmosFee`** (per part), `providerCommission`, `teamSide`, **`teamPaymentOption`**
  (`util/PaymentNets`; `ownerNet + platformNet + atmosFee = amount`).
- The public search's `maxPrice` compares with the owner's price as shown.
