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
 * Platform-wide money settings, edited by admins. Exactly one row exists —
 * {@code singleton} is UNIQUE and CHECKed true, so the database rejects a
 * second one. All fees are tiyin. The platform's money is the service fee on an
 * ordinary booking, the team-game fee per team and the casual-game service fee — each a
 * separate amount on top of the owner's price, never a gross-up and never rounded.
 *
 * <p>{@code payment_rounding_step} is still a column (changeset 049) but no longer read:
 * player prices are not rounded any more. It is left in place, unused, rather than dropped,
 * so a rollback of the application needs no rollback of the schema.
 */
@Entity
@Table(name = "platform_settings")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlatformSettings {

    /** Default team-game platform fee: 2 500 000 tiyin = 25 000 so'm per team. */
    public static final long DEFAULT_TEAM_GAME_PLATFORM_FEE = 2_500_000L;

    /** Default casual-game service fee per player: nothing for now. */
    public static final long DEFAULT_CASUAL_GAME_SERVICE_FEE = 0L;

    /** Default card fee: 150 basis points = 1.5%, what ATMOS takes from each card payment. */
    public static final int DEFAULT_CARD_FEE_BPS = 150;

    /** The highest card fee an admin may set: 1000 bps = 10%. */
    public static final int MAX_CARD_FEE_BPS = 1000;

    /** Default service fee on an ordinary booking (S, changeset 057): 500 000 tiyin = 5 000 so'm. */
    public static final long DEFAULT_BOOKING_SERVICE_FEE = 500_000L;

    /** The largest booking or team-game fee an admin may set: 10 000 000 tiyin = 100 000 so'm. */
    public static final long MAX_SERVICE_FEE = 10_000_000L;

    /**
     * Default minimum booking amount (T1, changeset 051): 5 000 000 tiyin = 50 000 so'm, used by
     * every stadium without a minimum of its own (or with one not above the team-game fee).
     */
    public static final long DEFAULT_MIN_BOOKING_AMOUNT = 5_000_000L;

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    /** Always true; UNIQUE + CHECK make this the single-row guard. */
    @Builder.Default
    @Column(nullable = false)
    private boolean singleton = true;

    @Builder.Default
    @Column(name = "team_game_platform_fee", nullable = false)
    private long teamGamePlatformFee = DEFAULT_TEAM_GAME_PLATFORM_FEE;

    @Builder.Default
    @Column(name = "casual_game_service_fee", nullable = false)
    private long casualGameServiceFee = DEFAULT_CASUAL_GAME_SERVICE_FEE;

    /** What ATMOS takes of each card split, in basis points. Prices are NOT grossed up by it. */
    @Builder.Default
    @Column(name = "card_fee_bps", nullable = false)
    private int cardFeeBps = DEFAULT_CARD_FEE_BPS;

    /** The platform's service fee on an ordinary booking (S), tiyin; the player pays P + S. */
    @Builder.Default
    @Column(name = "booking_service_fee", nullable = false)
    private long bookingServiceFee = DEFAULT_BOOKING_SERVICE_FEE;

    /** The minimum booking amount of a stadium that has none of its own, tiyin (owner's terms). */
    @Builder.Default
    @Column(name = "default_min_booking_amount", nullable = false)
    private long defaultMinBookingAmount = DEFAULT_MIN_BOOKING_AMOUNT;

    /**
     * The card-payment kill switch (changeset 066). While false no new card money starts —
     * see {@code CardPaymentGate}; payments already under way still finish. Off by default:
     * it is turned on only once fiscal receipts are verified with ATMOS.
     */
    @Builder.Default
    @Column(name = "card_payments_enabled", nullable = false)
    private boolean cardPaymentsEnabled = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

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
