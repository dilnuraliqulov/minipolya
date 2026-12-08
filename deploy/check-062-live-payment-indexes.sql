-- Run on staging (and production) BEFORE deploying changeset 062.
-- Every row returned is a group of payments that would violate one of the three partial
-- unique indexes 062 creates; Liquibase would then fail and the app would not start.
-- Read-only: it changes nothing. 0 rows = 062 applies cleanly.
--
--   psql "$DB_URL" -f deploy/check-062-live-payment-indexes.sql

-- 1. uq_payments_booking_live: one live card payment per (booking, payment type)
SELECT 'uq_payments_booking_live'          AS index_name,
       booking_id::text                    AS key_1,
       payment_type                        AS key_2,
       count(*)                            AS live_rows,
       string_agg(id::text || ' ' || status || ' ' || provider || ' ' || amount, ' | ' ORDER BY created_at) AS rows
FROM payments
WHERE booking_id IS NOT NULL
  AND method = 'card'
  AND amount > 0
  AND status IN ('processing', 'paid', 'captured', 'capture_pending', 'return_pending', 'completed')
GROUP BY booking_id, payment_type
HAVING count(*) > 1

UNION ALL

-- 2. uq_payments_gameteam_live: one live card payment per (game team, payment type)
SELECT 'uq_payments_gameteam_live',
       game_team_id::text,
       payment_type,
       count(*),
       string_agg(id::text || ' ' || status || ' ' || provider || ' ' || amount, ' | ' ORDER BY created_at)
FROM payments
WHERE game_team_id IS NOT NULL
  AND method = 'card'
  AND amount > 0
  AND status IN ('processing', 'held', 'paid', 'captured', 'capture_pending', 'return_pending', 'completed')
GROUP BY game_team_id, payment_type
HAVING count(*) > 1

UNION ALL

-- 3. uq_payments_share_live: one live game share per (game, player)
SELECT 'uq_payments_share_live',
       game_id::text,
       user_id::text,
       count(*),
       string_agg(id::text || ' ' || status || ' ' || provider || ' ' || amount, ' | ' ORDER BY created_at)
FROM payments
WHERE payment_type = 'game_share'
  AND game_id IS NOT NULL
  AND method = 'card'
  AND amount > 0
  AND status IN ('processing', 'paid', 'return_pending', 'completed')
GROUP BY game_id, user_id
HAVING count(*) > 1

ORDER BY 1, 2;
