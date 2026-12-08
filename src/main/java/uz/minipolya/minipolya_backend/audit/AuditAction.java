package uz.minipolya.minipolya_backend.audit;

/**
 * Every action the audit log records. The names are stable codes: they are stored in
 * {@code audit_log.action} and filtered on by the admin panel, so never rename one —
 * add a new code instead. {@code GET /api/admin/audit-log/actions} lists them.
 *
 * <p>Rows written before this enum existed may carry other codes (e.g.
 * {@code PLATFORM_SETTINGS_UPDATED}); the action filter still accepts them.
 */
public enum AuditAction {

    // ---- Admin ----
    ADMIN_LOGIN_SUCCEEDED,
    ADMIN_LOGIN_FAILED,
    APPLICATION_APPROVED,
    APPLICATION_REJECTED,
    STADIUM_APPROVED,
    STADIUM_REJECTED,
    STADIUM_BLOCKED,
    STADIUM_UNBLOCKED,
    STADIUM_STATUS_CHANGED,
    USER_BLOCKED,
    USER_UNBLOCKED,
    USER_ROLE_CHANGED,
    REFUND_RETRIED,
    REFUND_MARKED_MANUAL,
    /** F6: an admin settled a hold left needs_review — captured, released or refunded. */
    PAYMENT_REVIEW_RESOLVED,
    OWNER_LEGAL_DETAILS_CHANGED,
    STADIUM_NOTE_ADDED,
    /** The deposit and cancellation window, agreed with the owner by phone (D3). */
    STADIUM_BOOKING_TERMS_CHANGED,
    STADIUM_HOURS_CHANGED,
    SETTINGS_CHANGED,

    // ---- Owner ----
    STADIUM_CREATED,
    STADIUM_UPDATED,
    PRICING_RULE_CREATED,
    PRICING_RULE_UPDATED,
    PRICING_RULE_DELETED,
    CLOSURE_CREATED,
    CLOSURE_DELETED,
    PROMOTION_CREATED,
    PROMOTION_DEACTIVATED,
    MANUAL_BOOKING_CREATED,
    CASH_RECEIVED,
    /** E5: the owner marked a booking's remainder as not paid by the player. */
    REMAINDER_NOT_PAID,
    /** E6: a remainder mark undone — by the owner the same Tashkent day, or by an admin. */
    REMAINDER_MARK_UNDONE,
    BOOKING_CANCELLED_BY_OWNER,

    // ---- Player ----
    BOOKING_CREATED,
    BOOKING_CANCELLED_BY_USER,
    BOOKING_REMAINDER_PAID,
    /** R28: the player paid a pending booking again (another card after a decline). */
    BOOKING_PAYMENT_RETRIED,
    BOOKING_SERIES_CREATED,
    BOOKING_SERIES_CANCELLED,
    GAME_CREATED,
    GAME_JOINED,
    GAME_LEFT,
    GAME_CANCELLED,
    GAME_OPPONENT_LEFT,
    GAME_REMAINDER_PAID,
    /** Changeset 054: the team's leader changed how seriously the team plays. */
    TEAM_LEVEL_CHANGED,
    /** The leader renewed the team's invite link; the old one stopped working (never the code). */
    TEAM_INVITE_REGENERATED,
    /** The leader let members share the invite link, or stopped them. */
    TEAM_INVITE_SHARING_CHANGED,
    /** A player joined a team through its invite link (never the code). */
    TEAM_JOINED_BY_INVITE,
    PROFILE_UPDATED,
    /** The user shared their own Telegram contact with the bot; the number itself is never logged. */
    PHONE_SHARED_VIA_BOT,
    /** The same, from the Mini App's requestContact (Telegram-signed); never the number. */
    PHONE_SHARED_IN_MINIAPP,

    // ---- System ----
    BOOKING_CONFIRMED,
    BOOKING_EXPIRED,
    BOOKING_COMPLETED,
    GAME_CONFIRMED,
    GAME_COMPLETED,
    GAME_AUTO_CANCELLED,
    PAYMENT_COMPLETED,
    PAYMENT_RELEASED,
    /** F6: a hold's capture or give-back had no clear outcome; left for an admin. */
    PAYMENT_NEEDS_REVIEW,
    REFUND_CREATED,
    REFUND_FAILED,
    PROMOTION_EXPIRED
}
