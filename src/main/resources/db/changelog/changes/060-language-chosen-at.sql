--liquibase formatted sql

--changeset minipolya:060-language-chosen-at
--comment: When the user last chose their language themselves (/language in the bot, or Til in the Mini App). Null = never chosen: the bot's /start then speaks the Telegram app's language_code instead of the saved default. Backfill: a user whose language is not the default uz, or who has an audited language change, has chosen.
ALTER TABLE users ADD COLUMN language_chosen_at TIMESTAMPTZ;
UPDATE users u
SET language_chosen_at = u.updated_at
WHERE u.language <> 'uz'
   OR EXISTS (
        SELECT 1
        FROM audit_log a
        WHERE a.entity_type = 'user'
          AND a.entity_id = u.id
          AND a.action = 'PROFILE_UPDATED'
          AND a.changes LIKE '%"field":"language"%'
      );
