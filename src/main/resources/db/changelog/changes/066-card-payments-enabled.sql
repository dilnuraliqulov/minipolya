--liquibase formatted sql

--changeset minipolya:066-card-payments-enabled
--comment: The card-payment kill switch. While false, no new card money starts: player bookings, paying a pending booking again, card binding, team-game create / join / remainder and casual-game shares are refused with 409 CARD_PAYMENTS_DISABLED before any provider call. Payments already under way (holds, captures of existing holds, refunds, reversals, the reconcile job) still finish. Off by default: an admin turns it on once fiscal receipts are verified with ATMOS.
ALTER TABLE platform_settings ADD COLUMN card_payments_enabled BOOLEAN NOT NULL DEFAULT FALSE;
