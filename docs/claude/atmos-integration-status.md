# ATMOS integration — status report

> Written 26 Nov 2026 against branch `feature/atmos-sandbox` at `fc4ce62`. **Analysis only**:
> no code was changed, ATMOS was not called and the smoke script was not run.
>
> Citations: `J/` = `src/main/java/uz/minipolya/minipolya_backend/`. Paths without a prefix are
> relative to the backend repo root; `FE/` = `../minipolyaFrontend/`.
> **UNKNOWN** = could not be settled from the code or the facts supplied; not a guess.

## Facts from the server (supplied, not visible in the code)

- The server runs profiles `staging,atmos`, `ATMOS_ENVIRONMENT=sandbox`, `ATMOS_STORE_ID=11299`,
  `ATMOS_RECIPIENT_FIELD=store_id`, and `ATMOS_PLATFORM_RECIPIENT_ID` is **empty**.
- `deploy/atmos-smoke.sh` (normal mode) passed end to end: token, bind, pay/create, pre-apply,
  apply, get, reverse, remove-card.
- In the app, card binding works (cards ending 4364 and 2392 are bound).
- Booking payments first failed with `STPIMS-ERR-037` because `owner_legal_details.atmos_recipient_id`
  held invalid values. Both owners were set to `11299` by hand in the DB. After that `pay/apply`
  answered `STPIMS-ERR-041` **every time**, but reconcile found those payments **paid**. The cause
  is not known yet: `--bisect` has not been run on the server.
- Team games: `POST /hold/multiple/create` answered **HTTP 403 every time**. ATMOS says holds
  work in the sandbox. Audit `fc4ce62` fixed several hold bugs. `--hold` has not run against the
  real sandbox yet.
- `bind-card/init` answers `STPIMS-ERR-001` when the same card is added again.

---

## Summary

### What works
- **Token, card binding, card removal.** These work in the app and in the smoke script.
- **Ordinary booking, single-recipient payment** (`merchant/pay/create → pre-apply → apply`).
  The money is taken. The app misreads apply as `ERR-041`, but `PaymentSettler` and
  `PaymentReconcileService` call `pay/get` and confirm the booking. Nothing is charged twice and
  the player is not told the card was declined (`J/provider/atmos/AtmosPaymentProvider.java:420-428`,
  `J/service/PaymentSettler.java:96-125`).
- **`pay/get` and `pay/reverse`.** Both work in the smoke script.
- **The safety rails:**
  - FakePaymentProvider cannot run under `prod` or `atmos`.
  - `prod` requires `ATMOS_ENVIRONMENT=production`.
  - The staging-only fallback to our own store is fenced off from `prod`.
  - Response bodies are logged only after redaction.
  - Each row is locked before a reverse or capture, so nothing is reversed twice.

### What is blocked
- **Team games cannot be created on the sandbox.** `hold/multiple/create` answers 403. That is
  mapped to a 502 "To'lov tizimi vaqtincha ishlamayapti…" and no game is written
  (`J/provider/AtmosCodes.java:95-107`, `J/service/PaymentService.java:846-849`). Every team-game
  step after the hold (capture, release, joiner bulk charge, remainder) is therefore **unexercised
  against ATMOS**.
- **ERR-041 on every app `pay/apply`.** Payments still settle, but only after an extra `pay/get`.
  The player waits up to 20 s, and the job has to reconcile anything the settler misses.
- **🔴 Production blocker, unrelated to ATMOS: the public legacy webhooks.** `/webhooks/payme` and
  `/webhooks/click` are public and check no signature, and a missing `status` counts as success.
  Any player can get a booking **confirmed without paying**. See F1.

### What is untested on the sandbox
- Bulk payments (`merchant/bulk/pay/*`). Production uses them for every team-game join. On staging
  they never run, because the empty platform recipient collapses all splits into one payment.
- Every hold call after create: apply, capture, release and get.
- Reversing a **captured hold**. Which id to send is undocumented, and the code sends the hold id.
- A refund from a real **app** cancellation. The smoke script reverses, but no in-app cancellation
  is reported among the facts.
- Fiscal receipts (`ofd_items`). They are off on the server: `deploy/docker-compose.yml` does not
  pass the `ATMOS_OFD_CODE_*` variables (lines 170-178).
- Decline paths with a real declining card.

---

## A. Ordinary booking

### A1. Payment options and amounts

Notation (all tiyin, integer math only):
- `N` = the owner's hour price.
- `D = playerAmount(N) = roundUp(ceil(N·10000/(10000−bps)), step)` (`J/util/PriceCalculator.java:74`).
- `M` = the stadium's effective minimum: its own `min_booking_amount` if that is above the team
  fee, otherwise `platform_settings.default_min_booking_amount` (`J/service/CardPricing.java:77-82`).
- Default settings: bps = 150, step = 500 000 tiyin (5 000 so'm), default minimum = 5 000 000
  (`docs/claude/pricing.md:12-18`).

| Option | Charged now | Code |
|---|---|---|
| `FULL` | `D` | `J/service/BookingService.java:172-175` |
| `MINIMUM` (also the default) | `d = min(playerAmount(M), D)` | `J/service/BookingService.java:177`, `J/service/CardPricing.java:94-96` |
| Remainder (by card, later) | `r = D − paid` (`remainingForPlayer`) | `J/service/BookingService.java:250-272`, `J/service/CardPricing.java:179-185` |
| Retry after a decline | the same amount as the first attempt | `J/service/BookingService.java:200-231` |

**Example:** N = 150 000 so'm → D = 155 000. With M = 50 000, the deposit is 55 000 and the
remainder 100 000. The owner nets `floor(155 000 × 0.985)` = 152 675 (`docs/claude/pricing.md:52-53`).

**Who receives the money.** Every booking payment (full, deposit or remainder) is one split, 100 %
to the owner (`CardFeeSplit.toOwner`, `J/util/CardFeeSplit.java:38-41`). The platform takes
nothing. The recipient is `owner_legal_details.atmos_recipient_id`
(`J/service/PaymentService.java:959-963`).
- **Staging fallback:** if the recipient is blank, the payment goes to `ATMOS_STORE_ID` as one
  payment (`J/provider/atmos/AtmosPaymentProvider.java:288-297`).
- **Prod:** `RECIPIENT_MISSING` (`:909-921`).
- A **non-blank invalid** id is sent as-is. That is what produced `ERR-037`, which is mapped to a
  502.

**Endpoints.** One split means the **single** flow (`AtmosPaymentProvider.java:267-271, 314-341`):
1. `POST /merchant/pay/create {store_id=<recipient>, account=<payment UUID>, amount, [ofd_items]}`
2. `POST /merchant/pay/pre-apply {store_id=ATMOS_STORE_ID, transaction_id, card_token}`
3. `POST /merchant/pay/apply {store_id, transaction_id, otp="111111"}`

Bulk is used only with two or more splits. With `ATMOS_RECIPIENT_FIELD=terminal_id`, `store_id`
is ours and the recipient goes in `terminal_id` (`:886-894`).

**Fees.** ATMOS's fee is built into `D` (gross-up). `card_fee_expected` is stored on the row, and
`provider_commission` is stored from `commission_value` when ATMOS reports it
(`J/service/PaymentService.java:162-174, 877-884`). The player sees only one price
(`PriceFieldVisibilityTest`).

### A2. Status lifecycle

- **Booking:**
  - `pending` (with `expires_at = now + 10 min`, `application.yaml:83`) → `confirmed` →
    `completed`.
  - `pending` → `expired`.
  - `confirmed` → `cancelled_by_user` / `cancelled_by_owner`.
  - The payment status is `unpaid` / `partially_paid` / `paid`
    (`J/service/PaymentService.java:995-998`).
- **Payment row:**
  - It is written `processing` first, and its id is the ATMOS `account`
    (`J/service/PaymentService.java:813-827`).
  - It then moves to `paid` (and `applySuccessfulBookingPayment` confirms the booking), `failed`
    (a decline, with `decline_reason`), or stays `processing` (timeout, unreadable answer, or any
    refusal after create, `ERR-041` included: `:840-845`).
  - An unavailable or misconfigured code *before* create is a 502 and the row is rolled back
    (`:846-849`).
- **PaymentSettler.** It runs from `BookingController.settled` after the charge transaction has
  committed (`J/controller/BookingController.java:72-79`). It calls the same
  `PaymentReconcileService.reconcile` as the job, up to `attempts=6`, `delay=3s`, within
  `budget=20s` (`application.yaml:103-106`). It is wired **only for booking create, retry and
  pay-remainder**. Team-game and friends-game charges do not use it.
- **PaymentReconcileJob.** It runs every 5 min (`J/scheduler/PaymentReconcileJob.java:33`) on rows
  stuck more than 5 min in `processing`, `return_pending` or `capture_pending`
  (`J/service/PaymentReconcileService.java:50-54`). A charge still unconfirmed after 30 min
  becomes `failed` (`:52, 128-130`). All three values are **hard-coded constants**, not config.
- **BookingExpiryJob.** It runs every 60 s and skips bookings whose card payment is still
  `processing` or `capture_pending` (`J/scheduler/BookingExpiryJob.java:42-54`). So a booking
  whose answer was lost can hold the slot for up to about 35 min (30 min to abandonment, plus up
  to 5 min until the next job run).
- **Money after expiry.** If money arrives after the booking expired and someone else took the
  slot, it is refunded in full (`J/service/PaymentService.java:981-986, 1536-1550`).

### A3. Cancellation and refunds

- **Rule.** `deadline = startsAt − stadium.cancellation_hours` (default 24, set by an admin, range
  0–168) (`J/util/CancellationPolicy.java:33-45`).
  - **Player:** if `now ≤ deadline`, every card payment is refunded in full; otherwise nothing is
    refunded and the booking is still cancelled (`J/service/BookingService.java:553-558`).
  - **Owner or admin block:** always refunded in full (`:578-595`).
- **ATMOS call.** `POST /merchant/pay/reverse {transaction_id = success_trans_id, reason}`, always
  the whole transaction, with no `hold_amount` (`AtmosPaymentProvider.java:470-477`). Each row
  (deposit and remainder) is reversed separately (`J/service/PaymentService.java:1388-1403, 927-938`).
  **There is no partial refund**; the partial-reverse endpoints are deliberately unused.
- **Failures.** If ATMOS declines a reverse, the original becomes `refund_failed` and the refund
  row `failed`. An admin can then retry or mark it refunded by hand (`:1121-1141`). A timeout
  leaves the row `return_pending` for the job.
- **Cash** is never refunded through the platform (`:1057-1060`). If the remainder was paid in
  cash and the booking is cancelled in time, only the card part comes back; the owner settles the
  cash directly. There is no code path or UI prompt for that. **UNKNOWN** whether the owner is told.

### A4. Remainder

- **By card:** `POST /api/bookings/{id}/pay-remainder {cardId}`, before or after the game. It
  creates a `remainder` row, 100 % to the owner. The booking row is locked
  (`J/service/BookingService.java:250-272`).
- **"Naqd olindi":** `POST /api/owner/bookings/{id}/cash` records a `CASH` row for
  `remainingAmount` and sets `remainder_mark = cash_received`
  (`J/service/PaymentService.java:1455-1504`). It is refused while a card payment is in flight
  (`BookingService.java:326`).
- **"Toʻlanmadi":** `POST /api/owner/bookings/{id}/not-paid` sets a mark only. A later card
  payment clears it (`PaymentService.java:1006-1010`).
- **Undo** is allowed until the end of the mark's Tashkent day (an admin can undo at any time).
  Undoing a cash mark voids the cash row (`cancelled`) (`PaymentService.java:1423-1448`).
- **In Toʻlovlar** (admin): the remainder appears as type "Qoldiq" (card) or a "Naqd" row.
  "Toʻlanmadi" creates **no payment row**, so it is invisible on Toʻlovlar and only shown on
  bookings (`FE/src/admin/statuses.ts:33-44`).

---

## B. Team vs team

All in `J/service/TeamGameService.java`; money splits in `J/util/TeamPaymentQuote.java`.

### B1. Amounts

Notation (all tiyin):
- `P` = the game's pitch price, owner's terms.
- `F` = `platform_settings.team_game_platform_fee` (default 2 500 000 tiyin = 25 000 so'm).
- `M` = the effective minimum (as in A1).

| Option | Held / charged on joining | Platform split | Owner split | Remainder (owner's) |
|---|---|---|---|---|
| `minimum` (offered only if `F < M < P/2+F`) | `playerAmount(M)` | `ceil(F·10000/(10000−bps))`, which nets exactly `F` | the rest | `playerAmount(P/2+F) − paid` |
| `full` | `playerAmount(P/2+F)` | same | the rest | 0 |

Code: `TeamPaymentQuote.java:37-67`, `CardFeeSplit.withPlatformFee` (`J/util/CardFeeSplit.java:47-56`).
Side B gets the odd tiyin of an odd `P`.

**Example** (P = 200 000, M = 50 000): minimum 55 000 now and 75 000 later; full 130 000. The
platform split is about 25 381 so'm and nets 25 000 (`docs/claude/team-games.md:38-41`).

### B2. Flow and the ATMOS calls

| Step | What happens | Provider call → ATMOS |
|---|---|---|
| Create game | No booking. Team A's chosen amount is **held** (`TeamGameService.java:144-164`, `PaymentService.java:206-216, 857-874`). A declined hold means no game; an unavailable provider (this is where the **403** lands) is a 502. | `hold` → `POST /hold/multiple/create {card_token, duration, items[{store_id, account, payment_details, amount}]}` (all values as strings), then `confirmHold` → `PUT /hold/multiple/apply/{parent_id} {otp:"111111"}` (`AtmosPaymentProvider.java:500-548`) |
| Opponent joins, step 0 | Joining team set to `joining`, slot booked as a pending `source=game` booking, joiner's `processing` row; all committed before any provider call (`TeamGameService.java:273-296`) | — |
| Join, steps 1-2 | Charge the joiner (`:211-239`) | `charge`: **bulk** (`/merchant/bulk/pay/create → pre-apply → apply`) when there are two splits (owner and platform), which is always the case in prod (`AtmosPaymentProvider.java:353-379, 402-431`). On staging the fallback collapses it to one **single** payment to 11299. |
| Join, step 3 | Capture A's hold, **at join time, not at or after the game** (`TeamGameService.java:341-365`, `PaymentService.java:351-385`) | `captureHold` → `POST /hold/{parent_id}` (empty body: the full amount, no `ofd_items`) (`AtmosPaymentProvider.java:560-565`) |
| Capture refused | Undone: the joiner is reversed, the hold released, the booking deleted, the game `cancelled_slot_taken` (`TeamGameService.java:458-509`) | `pay/reverse` (each `success_trans_id`) plus `DELETE /hold/{id} {send_cancel_sms:true}` |
| Capture unanswered | 202 `PAYMENT_PENDING`; `resumeJoin` finishes it later (`PaymentReconcileJob.java:50`) | `GET /hold/{id}` |
| No opponent by the 3-hour point | `GameTimeoutJob` (every 60 s) → `endWaitingGame(cancelled_not_filled)` → release (`GameService.java:541-550`) | `DELETE /hold/{id}` |
| Slot taken by a booking | release (`GameService.java:519`) | `DELETE /hold/{id}` |
| Leader of a **waiting** game cancels | before the deadline: release; after the deadline: **capture** (kept); past the 3-hour point: release (`TeamGameService.java:554-613`) | `DELETE` or `POST /hold/{id}` |
| Leader of a **confirmed** game cancels | before the deadline: the leaver's payments reversed, game back to WAITING; after the deadline: kept; past the 3-hour point: the leaver forfeits and the team that stays is reversed | `pay/reverse` (for a captured hold: **with the hold id**, see B5) |
| Owner cancels, or admin blocks the stadium | both teams get everything back (`TeamGameService.java:620-629`) | reverse / release |
| Remainder by card | `POST /api/games/{id}/pay-remainder`, 100 % to the owner (`TeamGameService.java:682-713`) | single `pay/*` |
| Remainder in cash / not paid | `POST /api/games/{id}/cash {side}`, `/not-paid` (`TeamGameService.java:734-790`) | — |

**When `ATMOS_PLATFORM_RECIPIENT_ID` is empty:**
- **Staging:** every team-game split collapses to **one** item or payment of the same total to
  `ATMOS_STORE_ID`, with a WARN line (`AtmosPaymentProvider.java:288-303`). The platform's split is
  not really paid out, and the bulk flow is never exercised.
- **Prod:** `recipientOf` throws `PaymentProviderException("RECIPIENT_MISSING")` (`:909-915`).
  That is not an "unavailable" code, so the row becomes `failed` and
  `DeclineReason.of("RECIPIENT_MISSING")` falls back to **`CARD_DECLINED`**
  (`J/provider/DeclineReason.java:79-82`, `PaymentService.java:850-852`). Every team-game
  creation and join would be **shown to the player as a card decline** for what is our own
  misconfiguration.

### B3. How long a hold lasts

- `holdMinutes = max(0, minutes until the 3-hour point) + 120` (`TeamGameService.java:1107-1117`).
- The cap is `ATMOS_HOLD_MAX_MINUTES`, default 10 080 (`application.yaml:97`). Past it,
  `POST /api/games` answers 400: "A team game can be created at most 7 days before kick-off…"
  (`:1111-1114`).
- The horizon shown to players is `floor((10080 + 180 − 120)/1440)` = **7 days** (`:1125-1130`).
  The Mini App shows the Uzbek text from `docs/frontend-field-changes-2026-11-26.md`.
- ⚠ `deploy/docker-compose.yml` does **not** pass `ATMOS_HOLD_MAX_MINUTES` to the container
  (lines 151-169), so on the server the cap is always the default and cannot be changed through
  `.env`.
- ATMOS has never confirmed a maximum hold length (audit open question 8).
- `hold_till` from apply is parsed with `OffsetDateTime.parse`. The documented format
  (`2022-06-30T14:55:19.597`) has no zone, so parsing returns **null**, and the app keeps its own
  estimate, `now + duration` (`AtmosPaymentProvider.java:514, 981-994`;
  `PaymentService.java:899-901`). The zone ATMOS uses is UNKNOWN (open question 9).

### B4. What the player sees

- Per team: `price`, `remainderAmount`, `paidAmount`, `heldAmount` (held or `capture_pending` and
  not lapsed), `refundIfCancelledNow`, `cancellationDeadline` (`docs/claude/team-games.md:215-230`).
- A 502 if the provider is unavailable (this is the current 403 case).
- A 400 card decline (wrongly, in prod, when the platform recipient is missing).
- A 202 `PAYMENT_PENDING` while a capture is unclear.

### B5. Fake, simulated or bypassed logic in team games

- **Staging fallback** (above): the platform fee is never split out on staging, so bulk and
  multi-item holds are never exercised.
- **Captured-hold reversal** sends the **hold id** to `pay/reverse`, because a capture answer
  carries no `success_trans_id` the code reads (`PaymentService.java:920-938`, `TODO(ATMOS)`).
  This is unverified: audit open question 4.
- **Reconciling a capture or return relies on `GET /hold/{id}`**, which in `AtmosPaymentProvider`
  **never returns `CAPTURED`**: only HELD, PENDING or RELEASED (`AtmosPaymentProvider.java:600-613`).
  - `finishCapture` (`PaymentReconcileService.java:241-259`): if a capture went through but its
    answer was lost, it either captures again (if ATMOS still reports `confirmed:true`) or marks
    the row **RELEASED** with an error, although the money was taken.
  - `completeReturn` for a captured hold (`PaymentService.java:431-453`): it can call
    `releaseHold` on a captured hold, or record RELEASED **without reversing**.
  - The fake provider does return CAPTURED, so the unit tests pass. **Risk: money taken and
    recorded as released.** Needs a sandbox answer for `GET /hold/{id}` after a capture.
- **No fiscal receipt** for a captured hold: `ofd_items` is never sent on capture
  (`AtmosPaymentProvider.java:555-559`).
- **The joining charge** has no settle-now step. It relies on the 5-min job and the user gets
  `PaymentStepFailedException` (`TeamGameService.java:236-238`).
- **The legacy `team_game_split` arithmetic** survives for rows from before changeset 052
  (`J/util/TeamGameSplit.java`, `CardPricing.java:126-151`).
- **No team-game path bypasses ATMOS** under the `atmos` profile: every one goes through
  `PaymentProvider`. Under plain `staging` (`PAYMENTS_PROVIDER=fake`) everything is simulated by
  `FakePaymentProvider`.

---

## C. Step tables

Legend:
- **Unit-tested** = there is a test class covering the step (the class name is given). The
  `AtmosPaymentProviderTest` method names come from `docs/claude/atmos-endpoint-audit.md`.
- **Sandbox** = from the server facts above.

### C1. Ordinary booking

| Step | Provider call / endpoint | Implemented | Unit-tested | Sandbox | Known issue |
|---|---|---|---|---|---|
| Token | `POST /token` | ✅ | ✅ `AtmosPaymentProviderTest` | ✅ smoke + app | — |
| Bind card | `bind-card/init`, `/confirm` | ✅ | ✅ | ✅ (cards 4364, 2392) | Adding the same card again gives `ERR-001`, which is in `MISCONFIGURED` → 502 "service down" instead of "card already added" (`SavedCardService.java:138-150`, `AtmosCodes.java:97`) |
| Resend binding SMS | none (refused with `BIND_RESEND_UNSUPPORTED`) | ⚠ by design | ✅ | n/a | ATMOS documents no resend |
| Charge (deposit / full / remainder) | `pay/create → pre-apply → apply` | ✅ | ✅ `oneRecipientIsPaidThroughTheSinglePaymentEndpoints`, `BookingPaymentTest` | smoke ✅ / **app: apply → ERR-041 every time** | Cause UNKNOWN (see F5) |
| Settle an unclear answer | `pay/get` via `PaymentSettler` / job | ✅ | ✅ `PaymentSettlerTest`, `PaymentReconcileServiceTest`, `aClosedButConfirmedTransactionIsReadAsPaid` | ✅ (reconcile found them paid) | — |
| Retry after a decline | same charge | ✅ | ✅ `BookingPaymentRetryTest`, `…RaceTest` | not reported | — |
| Refund on cancellation | `pay/reverse` per row | ✅ | ✅ `BookingCancellationRefundTest`, `reverseGivesTheWholeTransactionBack` | smoke ✅ / app: **not reported** | Reverse window and past-window code UNKNOWN (open question) |
| Failed refund → admin | `retry-refund`, `mark-refunded` | ✅ | ✅ `AdminPaymentControllerTest` | ❌ | — |
| Remove card | `partner/remove-card` | ✅ | ✅ | ✅ smoke | — |
| Cash / not-paid marks | none | ✅ | ✅ `ManualBookingPaymentTest` and others | n/a | — |

### C2. Team vs team

| Step | Provider call / endpoint | Implemented | Unit-tested | Sandbox | Known issue |
|---|---|---|---|---|---|
| Create → hold | `POST /hold/multiple/create` | ✅ | ✅ `aHoldIsCreatedWithItsItemsAndAppliedWithTheTokenOtp`, `TeamGameCreateTest` | ❌ **HTTP 403** | Cause UNKNOWN; run `--hold` (F6) |
| Apply hold | `PUT /hold/multiple/apply/{id}` | ✅ | ✅ (per-item result, earliest `hold_till`) | ❌ never reached | `hold_till` zone-less, so it parses to null |
| Single hold | `/hold/create`, `/hold/apply/{id}` | ❌ not used by the app | — | ❌ (`--hold` not run) | Becomes the fix if only `multiple` is forbidden |
| Join: joiner charge | `bulk/pay/*` (prod) or single (staging fallback) | ✅ | ✅ `twoRecipientsStillGoThroughTheBulkEndpoints`, `TeamGameJoinPaymentTest` | ❌ bulk never run | Smoke has no bulk mode |
| Capture | `POST /hold/{parent_id}` | ✅ | ✅ `TeamGameOperationMappingTest` | ❌ | parent id vs item `hold_id` UNKNOWN (open question 3); no `ofd_items` |
| Release | `DELETE /hold/{id}` | ✅ | ✅ `aReleaseIsADoneRelease…` (OK, -145 and -144 all count as done) | ❌ | — |
| Get hold | `GET /hold/{id}` | ✅ | ✅ | ❌ | Never yields CAPTURED, so capture/return reconciliation is at risk (B5) |
| Reverse a captured hold | `pay/reverse` with the hold id | ⚠ guessed | ✅ (fake only) | ❌ | Open question 4 |
| Timeout at the 3-hour point | `GameTimeoutJob` → release | ✅ | ✅ `TeamGameWaitingEndTest` | ❌ | — |
| Cancel bands | release / capture / reverse | ✅ | ✅ `TeamGameConfirmedCancelTest`, `TeamGameRefundPreviewTest` | ❌ | — |
| Remainder (card / cash / not paid) | single `pay/*` / none | ✅ | ✅ `TeamGameRemainderTest` | ❌ | — |
| Platform split | `ATMOS_PLATFORM_RECIPIENT_ID` | ✅ | ✅ | ❌ (empty on the server) | Prod: reported as `CARD_DECLINED` (B2) |

---

## D. Configuration and safety

### Profiles

| Profiles | Provider | Notes |
|---|---|---|
| `dev` | Fake (`app.payments.provider=fake` is the default, `application.yaml:92`) | `/api/dev/fake-payments` exists only under `dev & !atmos` (`J/controller/DevFakePaymentController.java:19-20`) |
| `staging` | Fake | `application-staging.yaml` |
| `staging,atmos` | `AtmosPaymentProvider` (`@Profile("atmos")`, `AtmosPaymentProvider.java:79`), real sandbox | Fallback to our own store is on |
| `prod,atmos` | `AtmosPaymentProvider` | Requires `ATMOS_ENVIRONMENT=production` (`J/provider/atmos/AtmosEnvironmentGuard.java:36-49`); the fallback is forced off (`AtmosPaymentProvider.java:132-133`) |

### Environment variables used
- **Required under `atmos`:** `ATMOS_BASE_URL`, `ATMOS_CONSUMER_KEY`, `ATMOS_CONSUMER_SECRET`,
  `ATMOS_STORE_ID`. Startup fails without them (`AtmosPaymentProvider.java:150-176`,
  `J/config/env/RequiredEnvironmentPostProcessor.java:83-92`).
- **Optional:**
  - `ATMOS_PLATFORM_RECIPIENT_ID`: only a WARN if missing.
  - `ATMOS_RECIPIENT_FIELD`: `store_id` (default) or `terminal_id`.
  - `ATMOS_ENVIRONMENT`: empty means sandbox.
  - `ATMOS_OFD_CODE_RENTAL` / `_SERVICE`: receipts are sent only if both are set.
  - `ATMOS_HOLD_MAX_MINUTES`.
  - `PAYMENTS_PROVIDER`.
  - `CARD_TOKEN_KEY` (AES-256-GCM; required under `prod` and `atmos`).
- **Not configurable:** `app.atmos.timeout-seconds: 30` and `app.payments.settle-now.*` are fixed
  in `application.yaml:103-106,153`. The reconcile constants are Java constants.

### Staging-only fallbacks and their prod guards
- **Pay our own store when a recipient is unknown:** `fallbackToOwnStore = staging && !prod`
  (`AtmosPaymentProvider.java:132-133`). It applies only to a **blank** id; an invalid id is sent
  as-is.
- **FakePaymentProvider:**
  - It is `@Profile("!atmos")` and `@ConditionalOnProperty(provider=fake)`, and refuses to start
    under `prod` or `atmos` (`J/provider/FakePaymentProvider.java:71-72, 146-149`;
    `FakeProviderGuardTest`).
  - `docker-compose.yml:158` defaults `ATMOS_ENVIRONMENT` to `sandbox`.
  - The smoke script refuses to run against production unless `ATMOS_SMOKE_ALLOW_PRODUCTION=yes`
    (`deploy/atmos-smoke.sh:155-160`).

### Logging and masking
- **Request bodies are never logged.**
- A non-OK response body is logged **redacted by field name** and cut at 800 characters
  (`J/provider/atmos/AtmosSafeBody.java`; `AtmosPaymentProvider.java:661-674, 870-876`).
- Expected codes (`-092`, `-100`, `-142/-144/-145`) and declines are logged at INFO; everything
  else at WARN; misconfiguration codes also at ERROR in `DeclineReason.of`.
- The line `ATMOS single payment: account=… createStore=… recipientField=… receipts=… amount=…` is
  logged at INFO on every booking charge (`:325-327`).
- The `toString` of `ChargeRequest` and `HoldRequest` masks the token
  (`J/provider/ChargeRequest.java:40-43`).
- ⚠ **Stale doc:** the class Javadoc still says response bodies are never logged
  (`AtmosPaymentProvider.java:71-72`), which `fc4ce62` contradicts.

### Admin provider check
- `GET /api/admin/payments/provider-check` (`J/controller/admin/AdminPaymentController.java:69-72`)
  asks for a **fresh** token.
- It answers `{status, provider, host, environment, errorCode}`. It never contains a token or URL
  and writes no audit entry.
- It is shown on the Sozlamalar page (`FE/src/admin/pages/settings/SettingsPage.tsx`). It proves
  only that the credentials and network work, **not** hold permissions: it would say OK while
  holds are 403.

---

## E. Admin and owner views

**Admin Toʻlovlar** (`FE/src/admin/pages/payments/PaymentsPage.tsx`, `PaymentPanel.tsx`; backend
`J/dto/response/AdminPaymentResponse.java`):
- **Columns:** Vaqt · Toʻlovchi · Turi · Maydon · Summa · **Taqsimot** ("Egaga", "Platformaga",
  "ATMOS", from `ownerNet` / `platformNet` / `atmosFee`; "—" for cash) · Usul · Holat ·
  **ATMOS ID** (`providerTxnId`, copyable) (`PaymentsPage.tsx:87-166`).
- **Statuses shown:**
  - `held` "Ushlab turilgan", `captured` "Yechildi", `released` "Boʻshatildi"
  - `refunded`, `return_pending`, `capture_pending`, `processing`
  - `refund_failed`, `cancelled` (voided cash), `failed` (`FE/src/admin/statuses.ts:68-85`)
- **Tabs:** Barchasi; Qaytarishlar (`type=refund`, failed refunds first); Ushlab turilgan
  (`status=held`) (`FE/src/admin/api/payments.ts:140-149`).
- **Summary cards:** app revenue, ATMOS fees, platform revenue, owner payouts, refunded, held now.
- **The detail panel adds:**
  - exact amounts and `providerCommission` "ATMOS ushlab qoldi";
  - refund reason and manual-refund marking;
  - the status timeline (from the audit log);
  - linked payments;
  - retry-refund / mark-refunded buttons.

**What appears where:**
- **Holds:** shown as one `team_game` row whose status moves held → capture_pending → captured, or
  → return_pending → released. A release creates no row (only a `PAYMENT_RELEASED` audit entry,
  shown in the timeline).
- **Refunds:** new negative `refund` rows.
- **Captures:** a status change only.

**Gaps:**
- The response has **no `ofdUrl`** (receipt link), **no `providerSuccessTxnIds`** (what a reverse
  uses), **no `holdExpiresAt`**, and **no team side or game-team id**, so an admin cannot match a
  payment to team A or B or see when a hold lapses.
- The "Ushlab turilgan" tab filters `status=held` only, so `capture_pending` and `return_pending`
  holds are left out.
- No filter for `processing` rows older than X (the stuck payments).
- `providerTxnId` holds a comma-joined list for bulk payments; the UI shortens it into one value.
- **Owner:** there is no payments list. Money shows per booking (`paidInApp`, `paidInCash`,
  `ownerReceives`; `docs/claude/pricing.md:92-98`). "Toʻlovlar" in the owner app is only the
  contract or payouts label (`FE/src/miniapp/i18n/locales/uz.json:848`). Owners have **no payout
  view**: what ATMOS actually settled to their account is not shown anywhere.
- **Revenue:** owner revenue is still defined two ways (`docs/claude/deferred.md:13-17`).

---

## F. Gaps before production (prioritized)

| # | Gap | Priority | Detail |
|---|---|---|---|
| F1 | **Public, unsigned legacy webhooks** | **BLOCKER** | `/webhooks/payme` and `/webhooks/click` are `permitAll` (`J/config/SecurityConfig.java:47`), with no signature check (`J/controller/WebhookController.java:25-37`). A missing `status` counts as **success** (`J/service/PaymentService.java:1624-1627`). Exploit: a player with a pending booking calls `POST /api/payments/initiate {provider:"payme"}`, gets back `paymentId`, then posts `{"txnId":"mock-<paymentId>"}` to `/webhooks/payme`. The booking is **confirmed with no money** (`PaymentService.java:1176-1202, 1285-1311, 1523-1527`). The same works for friends games via `POST /api/games/{id}/pay?provider=payme`. Active in every profile, prod included. Remove or profile-gate the legacy checkout and webhooks before go-live. |
| F2 | `ATMOS_PLATFORM_RECIPIENT_ID` | **BLOCKER** (team games) | Empty on the server; must be issued by ATMOS. In prod its absence shows as `CARD_DECLINED` (B2): map `RECIPIENT_MISSING` to a 502 or a startup failure under `prod`. |
| F3 | Hold 403 | **BLOCKER** (team games) | Run `--hold` (H2). If only `/hold/multiple/*` is forbidden, switch the app to `/hold/create` + `/hold/apply/{id}` (needs the endpoint remembered on the row, a schema change) or get it opened. If both are forbidden, it is ATMOS's subscription (audit open question 7). |
| F4 | `store_id` vs `terminal_id` for recipients | **BLOCKER** | Which field pays out to an owner is not documented (open question 1). Prove it on the sandbox with a **second** store or terminal that is not 11299. Today every recipient is 11299 = our own store, so a wrong field is invisible. |
| F5 | `ERR-041` on every app `pay/apply` | **SHOULD** (works, but slow and fragile) | With owners set to 11299 and `recipient_field=store_id`, the app's `pay/create` `store_id` now **equals** the smoke script's. `ofd_items` is off on the server (compose does not pass the OFD codes). So of the three `--bisect` differences, only **`account` = 36-char UUID** is left. Two differences `--bisect` does **not** cover: **amount** (the app charges 5 500 000+ tiyin, the smoke 50 000) and **card-token age** (the app uses a token bound earlier and stored encrypted; the smoke binds a fresh one). Cause UNKNOWN until it runs. |
| F6 | Reconciling captured holds | **BLOCKER** (team games) | `getHold` never returns CAPTURED, so a lost capture or return can end RELEASED without the money being given back (B5). Needs the sandbox answer to `GET /hold/{id}` after a capture, and the reversal id for a captured hold (open question 4). |
| F7 | Owner onboarding of `atmos_recipient_id` | **BLOCKER** | An admin types it by hand. It is validated only as non-blank and ≤ 50 characters when the contract is `signed` (`J/service/OwnerLegalDetailsService.java:84-92`). There is no format check and no ATMOS-side check. The invalid values that caused `ERR-037` got in this way, and in prod each would be a 502 on every booking of that owner's stadiums. Add a format rule and a "test payout" step. `canReceivePayouts()` exists but `PaymentService` does not consult it (`J/entity/OwnerLegalDetails.java:74-76`; `PaymentService.java:959-963`). |
| F8 | Fiscal receipts (IKPU / `ofd_items`) | **BLOCKER** (legal; confirm with an accountant) | Off on the server. Codes are not known. Never sent on a hold capture (team games produce **no receipt**). Not supported per item in bulk (undocumented). `ofd_url` is stored but never shown to the admin or the player. |
| F9 | Idempotency / double charge | **SHOULD** (verify) | `account` = our payment UUID, written before the call; nothing is re-sent on a timeout; booking rows are locked for retry and remainder; `stillAsSeen` checks before every reverse or capture. **UNKNOWN** whether ATMOS itself rejects a duplicate `account`. Two taps on "create booking" are stopped by the EXCLUDE constraint, not by an idempotency key. |
| F10 | Decline-code coverage | **SHOULD** | `DECLINES` in the provider (`AtmosPaymentProvider.java:91-98`) lists 6 codes; `DeclineReason.KNOWN_DECLINES` lists more. `-088` and `-098` at apply are not in `DECLINES`, so they become `PaymentProviderException` → the row stays `processing` → reconcile. Same-card re-bind (`ERR-001`) shows as "service down". Not one real decline has been seen on the sandbox. |
| F11 | Callbacks | **NICE-TO-HAVE** | None. Every outcome is pulled (`pay/get`, `GET /hold`). Fine for now; a callback would shorten the ERR-041 path. |
| F12 | Monitoring and alerts | **SHOULD** | Only logs. No alert on `refund_failed`, on rows stuck in `processing` / `capture_pending` / `return_pending`, on 403/401/misconfiguration codes (logged at ERROR), or on token failures. The provider check is manual. |
| F13 | Reconciling holds against ATMOS | **SHOULD** | No periodic sweep compares our `held` rows with ATMOS (a hold lapsing at ATMOS while we think it is held). `heldTeamTotal` relies on our own `hold_expires_at` estimate. |
| F14 | `ATMOS_HOLD_MAX_MINUTES` not passed by compose | **NICE-TO-HAVE** | Add it to `deploy/docker-compose.yml` so the cap can change without a release. |
| F15 | The OTP `111111` in production | **SHOULD** (ask ATMOS) | Hard-coded (`AtmosPaymentProvider.java:103`); open question 11. |
| F16 | Single instance only | **SHOULD** | The jobs have no ShedLock (`CLAUDE.md`). |

---

## G. Leftovers

- **Legacy Payme/Click:** `J/provider/PaymeProvider.java`, `ClickProvider.java` (mock URLs plus
  TODOs), `LegacyCheckoutProvider.java`, `J/controller/WebhookController.java`;
  `PaymentService.initiateBookingPayment`, `initiateGamePayment`, `handleProviderCallback`,
  `withMockTxnId`, `SUCCESS_TOKENS`; `POST /api/payments/initiate`; and the no-`cardId` branch of
  `POST /api/games/{id}/pay`. The `COMPLETED` status exists only for these. **Remove** (F1).
- **`J/util/TeamGameSplit.java`:** used only for rows from before changeset 052.
- **TODOs:**
  - `TODO(ATMOS)` ×8 in `AtmosPaymentProvider`, ×1 in `PaymentProvider`, ×1 in `PaymentService`
    (the captured-hold reverse).
  - Plain TODOs: `WebhookController.java:27,34`, `PaymeProvider.java:19`, `ClickProvider.java:19`,
    `PaymentService.java:1576`.
- **Out-of-date docs and comments:**
  - `docs/claude/payments.md:49-50`: the operations table still says `charge` →
    `bulk/pay/create` and `confirmCharge` → `bulk/pay/apply`. Single-recipient payments use
    `pay/*` (as the same file says further down, lines 112-119).
  - `AtmosPaymentProvider.java:71-72`: "Never logged: request or response bodies". Responses are
    now logged, redacted.
  - `application.yaml:90-91`: "The real ATMOS client replaces this once its API docs land".
  - `.env.example:30-31`: says `SPRING_PROFILES_ACTIVE=atmos`; it should be `staging,atmos` or
    `prod,atmos`.
  - `docs/claude/atmos-endpoint-audit.md:253-257` runs `docker compose` from the repo root, but
    the compose file is in `deploy/`. **UNKNOWN** whether the server has a root-level compose file.
  - `docs/claude/deferred.md:22-25`: still correct about the webhook, but understates the risk.
  - `CLAUDE.md` project tree: still lists `LegacyCheckoutProvider (legacy)` without the security
    note.

---

## H. Next test steps on the server

All from `~/minipolya/minipolyaBackend/deploy`; adjust the path if it differs.

**Cards:**
- The smoke script asks for the card at run time. Use an **ATMOS sandbox test card from
  docs.atmos.uz → "Песочница"** (OTP `111111`). The exact sandbox card numbers are not in this
  repo, by design: UNKNOWN here.
- In-app tests use the already-bound cards ending **4364** and **2392**.
- Declining test cards: **UNKNOWN** whether the sandbox offers any. Ask ATMOS.

1. **Find the ERR-041 cause** (sandbox test card):
   ```bash
   ./atmos-smoke.sh --bisect
   ATMOS_SMOKE_AMOUNT=5500000 ./atmos-smoke.sh --bisect   # same amount as an app deposit (55 000 so'm)
   docker compose logs --since 30m backend | grep -E 'ATMOS single payment|ATMOS (refused|answered)'
   ```
   If every variant passes, the remaining suspects are amount and token age. Then make one app
   booking with card 4364 and compare its `ATMOS single payment:` line with the smoke run.
2. **Diagnose the hold 403** (sandbox test card):
   ```bash
   ./atmos-smoke.sh --hold
   docker compose logs --since 30m backend | grep 'ATMOS refused'      # gateway fault body
   ```
   Record whether `/hold/create` and `/hold/multiple/create` differ, which id capture and cancel
   accept, and what `GET /hold/{id}` answers **after a capture** (needed for F6).
3. **The whole surface on one binding** (sandbox test card): `./atmos-smoke.sh --all`
4. **Check what the server sends:**
   ```bash
   docker compose exec -T backend printenv | grep -E 'ATMOS_(ENVIRONMENT|STORE_ID|RECIPIENT_FIELD|HOLD_MAX_MINUTES|OFD)'
   docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "select user_id, atmos_contract_status, atmos_recipient_id from owner_legal_details;"'
   ```
5. **In-app refund** (card 2392): book with MINIMUM more than 24 h ahead, then cancel as the
   player. Expect a `pay/reverse` OK, a negative `refund` row and the original `refunded`.
   Repeat as the owner, inside 24 h.
6. **In-app remainder** (card 4364): pay a deposit, then `pay-remainder`. Separately, on a second
   booking, use "Naqd olindi" and undo it.
7. **Stuck payments:**
   ```bash
   docker compose exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "select id,status,payment_type,updated_at from payments where status in ('"'"'processing'"'"','"'"'capture_pending'"'"','"'"'return_pending'"'"','"'"'refund_failed'"'"') order by updated_at;"'
   ```
8. **After the 403 is fixed** (cards 4364 as team A and 2392 as team B, two leaders): create a
   team game, join it, then cancel both before and after the deadline; let one game time out at
   the 3-hour point. Check that the rows go held → captured / released and that each refund
   reverses.
9. **Production preparation, no sandbox call:** fix F1 and F2 in code before any `prod,atmos`
   deploy.
