--liquibase formatted sql

--changeset minipolya:062-uq-payments-booking-live
--comment: At most one live card payment per booking and payment type (its first payment, its remainder). Live = on its way or arrived and not given back. A second one — a double tap, a retry while the first answer is unclear — is refused by the database before any money moves (the row is flushed before the provider is called) and answered 409 PAYMENT_IN_PROGRESS. Failed, refunded, released, cancelled, refund_failed and needs_review rows, cash rows and refund rows (amount < 0) are not live. Check staging first with deploy/check-062-live-payment-indexes.sql.
CREATE UNIQUE INDEX uq_payments_booking_live ON payments (booking_id, payment_type)
    WHERE method = 'card'
      AND amount > 0
      AND status IN ('processing', 'paid', 'captured', 'capture_pending', 'return_pending', 'completed');
--rollback DROP INDEX uq_payments_booking_live;

--changeset minipolya:062-uq-payments-gameteam-live
--comment: At most one live card payment per team-game team and payment type: its hold or join charge (team_game) and its remainder. A held hold counts as live. Same 409 PAYMENT_IN_PROGRESS.
CREATE UNIQUE INDEX uq_payments_gameteam_live ON payments (game_team_id, payment_type)
    WHERE method = 'card'
      AND amount > 0
      AND status IN ('processing', 'held', 'paid', 'captured', 'capture_pending', 'return_pending', 'completed');
--rollback DROP INDEX uq_payments_gameteam_live;

--changeset minipolya:062-uq-payments-share-live
--comment: At most one live card payment of a player's share of a casual game. Same 409 PAYMENT_IN_PROGRESS.
CREATE UNIQUE INDEX uq_payments_share_live ON payments (game_id, user_id)
    WHERE payment_type = 'game_share'
      AND method = 'card'
      AND amount > 0
      AND status IN ('processing', 'paid', 'return_pending', 'completed');
--rollback DROP INDEX uq_payments_share_live;
