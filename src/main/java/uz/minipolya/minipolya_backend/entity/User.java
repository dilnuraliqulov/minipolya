package uz.minipolya.minipolya_backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import org.hibernate.annotations.UuidGenerator;
import java.util.UUID;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Platform user. Everyone can book (player is the default, no flag needed).
 * {@code isOwner} / {@code isAdmin} promote the same record to owner / admin —
 * a single user can be both an owner and a player at once.
 */
@Entity
@Table(name = "users")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class User {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    /** Nullable: Telegram initData carries no phone, so a Telegram-created user starts without one. */
    @Column(length = 20, unique = true)
    private String phone;

    /**
     * When Telegram last confirmed {@link #phone} as the user's own (a contact they shared with
     * the bot, or the Mini App's requestContact). Null = no verified phone: booking, team games
     * and owner registration answer 409 PHONE_REQUIRED.
     */
    @Column(name = "phone_verified_at")
    private OffsetDateTime phoneVerifiedAt;

    @Column(nullable = false, length = 120)
    private String name;

    /** Set only by the user themselves (PATCH /api/users/me), never from Telegram; null until then. */
    @Column(name = "first_name", length = 60)
    private String firstName;

    /** Same rule as {@link #firstName}. */
    @Column(name = "last_name", length = 60)
    private String lastName;

    @Column(name = "telegram_id", unique = true)
    private Long telegramId;

    @Builder.Default
    @Column(nullable = false, length = 8)
    private String language = "uz";

    /**
     * When the user last chose {@link #language} themselves (/language in the bot, Til in the
     * Mini App). Null = never chosen, so {@code language} is only the default: the bot's
     * /start then follows the Telegram app's language_code instead.
     */
    @Column(name = "language_chosen_at")
    private OffsetDateTime languageChosenAt;

    @Builder.Default
    @Column(name = "is_owner", nullable = false)
    private boolean isOwner = false;

    @Builder.Default
    @Column(name = "is_admin", nullable = false)
    private boolean isAdmin = false;

    /** Blocked by an admin: cannot sign in, and an existing JWT stops working at once. */
    @Builder.Default
    @Column(name = "is_blocked", nullable = false)
    private boolean isBlocked = false;

    /**
     * Admin password sign-in only (see AdminAuthService); null for everyone who signs in
     * through Telegram. Unique case-insensitively in the database.
     */
    @Column(length = 64)
    private String username;

    /**
     * The Telegram profile photo's link (https://t.me/... only), from the signed initData of the
     * Mini App sign-in. Never typed by the user; null until Telegram sends one.
     */
    @Column(name = "photo_url", length = 512)
    private String photoUrl;

    /**
     * The profile picture the user picked from the Mini App's fixed set ({@link
     * uz.minipolya.minipolya_backend.util.ProfileAvatars}); null when none was picked.
     */
    @Column(name = "avatar", length = 32)
    private String avatar;

    /** BCrypt hash, never the password itself. Admin password sign-in only. */
    @Column(name = "password_hash", length = 100)
    private String passwordHash;

    /** Wrong passwords in a row since the last success or lockout. */
    @Builder.Default
    @Column(name = "failed_login_attempts", nullable = false)
    private int failedLoginAttempts = 0;

    /** Password sign-in is refused until this moment; null when not locked. */
    @Column(name = "locked_until")
    private OffsetDateTime lockedUntil;

    /**
     * When the password last changed. Tokens issued before this are refused by
     * JwtAuthFilter, so a password reset in the database signs out every older session.
     */
    @Column(name = "password_changed_at")
    private OffsetDateTime passwordChangedAt;

    /** Latest successful password sign-in. */
    @Column(name = "last_login_at")
    private OffsetDateTime lastLoginAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    /** A phone Telegram confirmed as the user's own. */
    public boolean hasVerifiedPhone() {
        return phone != null && phoneVerifiedAt != null;
    }

    @PrePersist
    void onCreate() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }
}
