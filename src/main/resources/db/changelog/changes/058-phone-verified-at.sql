--liquibase formatted sql

--changeset minipolya:058-phone-verified-at
--comment: When the user's phone was last confirmed by Telegram (their own contact, shared with the bot or from the Mini App's requestContact). Booking, team games and owner registration need it (409 PHONE_REQUIRED without). Phones saved before this change are kept and count as verified, so nothing changes for those users.
ALTER TABLE users ADD COLUMN phone_verified_at TIMESTAMPTZ;
UPDATE users SET phone_verified_at = updated_at WHERE phone IS NOT NULL;
