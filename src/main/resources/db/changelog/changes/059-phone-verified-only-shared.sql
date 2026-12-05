--liquibase formatted sql

--changeset minipolya:059-phone-verified-only-shared
--comment: Corrects 058, which marked every saved phone as verified. A phone counts as verified only when the last audited write of it was the user's own Telegram contact (PHONE_SHARED_VIA_BOT, or PHONE_SHARED_IN_MINIAPP after 058). A phone typed into PATCH /api/users/me (PROFILE_UPDATED with phoneChanged), or one with no audited write at all (seed or hand-inserted rows), goes back to unverified: the Mini App asks for it once through Telegram before the next booking. Every user-facing phone write has been audited since the profile phone and the bot arrived together (fda0918), so the audit log tells the two apart.
UPDATE users u
SET phone_verified_at = NULL
WHERE u.phone_verified_at IS NOT NULL
  AND COALESCE((
        SELECT a.action
        FROM audit_log a
        WHERE a.entity_type = 'user'
          AND a.entity_id = u.id
          AND (a.action IN ('PHONE_SHARED_VIA_BOT', 'PHONE_SHARED_IN_MINIAPP')
               OR (a.action = 'PROFILE_UPDATED' AND a.changes LIKE '%"phoneChanged"%'))
        ORDER BY a.created_at DESC, a.id DESC
        LIMIT 1
      ), '') NOT IN ('PHONE_SHARED_VIA_BOT', 'PHONE_SHARED_IN_MINIAPP');
