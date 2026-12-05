package uz.minipolya.minipolya_backend.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import uz.minipolya.minipolya_backend.provider.DeclineReason;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import uz.minipolya.minipolya_backend.entity.Booking;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * A booking as returned to clients. {@code cancellationPolicy} lets players see
 * the terms before confirming; {@code refundAmount} is populated only on the
 * response to a cancellation.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BookingResponse {

    private UUID id;
    private UUID stadiumId;
    private String stadiumName;
    /** R31: the stadium's cover photo (lowest position), relative like every upload; player view, absent without photos. */
    private String stadiumCoverPhotoUrl;
    /** R31: the stadium's district; absent on stadiums added before districts. */
    private String stadiumDistrict;
    /** R31: the stadium's format ({@code 5x5} … {@code 11x11}). */
    private String stadiumFormat;
    private UUID userId;
    private UUID gameId;
    private UUID seriesId;
    private String source;
    private String status;
    private OffsetDateTime startsAt;
    private OffsetDateTime endsAt;

    /**
     * The working day this hour belongs to: the day whose opening started it. The same as
     * {@code startsAt}'s own Tashkent date except for an hour after midnight, which belongs
     * to the evening before (a 00:00 Sunday slot of a Saturday 08:00-02:00 stadium has the
     * Saturday date here).
     */
    private LocalDate workingDate;

    /**
     * True when the hour falls after midnight, so it is listed under the previous working
     * day. Absent otherwise.
     */
    private Boolean afterMidnight;
    private Integer durationHours;

    /**
     * The breakdown of a booking made under the service-fee model (changeset 057):
     * {@code pitchPrice} is the owner's price P as set, {@code serviceFee} the platform's fee S
     * frozen on the booking, and {@code price = pitchPrice + serviceFee}. Absent on older
     * bookings, manual bookings and game bookings.
     */
    private Long pitchPrice;
    private Long serviceFee;

    /** The fiscal receipt link of the latest card payment, when ATMOS returned one. */
    private String ofdUrl;

    /**
     * Tiyin. {@code price} is what the player pays for the whole booking — the player price
     * D, the sum of its slots' player prices (the owner's own price on a manual booking).
     * {@code paidAmount} is what has been paid of it and {@code remainingAmount} what is
     * left: the same amount whether the player pays it in the app or the owner takes it in
     * cash.
     */
    private Long price;
    private Long paidAmount;
    private Long remainingAmount;
    private Booking.PaymentStatus paymentStatus;

    /** Owner and admin views only: the owner's own price for the booking. */
    private Long ownerPrice;
    /** Owner and admin views only: card money paid in the app and kept (refunds excluded). */
    private Long paidInApp;
    /**
     * Owner and admin views only: what the owner receives — the owner's share of the card
     * money kept, after ATMOS's fee, plus the cash taken.
     */
    private Long ownerReceives;
    /** Admin view only: what ATMOS takes of the card money kept. */
    private Long atmosFee;

    /**
     * E4 (every view): tiyin of cash the owner took for this booking that still counts (a
     * cash row voided by undoing the mark does not). 0 when none.
     */
    private Long paidInCash;
    /**
     * E4/E8 (every view): the owner's mark on the remainder — {@code cash_received} or
     * {@code not_paid}; absent when there is none.
     */
    private Booking.RemainderMark remainderMark;
    /** E8, owner and admin views: when the mark was set (UTC); absent with no mark. */
    private OffsetDateTime remainderMarkedAt;
    /**
     * E8, owner view only: until when the owner may undo the mark themselves — the end of the
     * Tashkent day it was set (UTC); afterwards only an admin can. Absent with no mark.
     */
    private OffsetDateTime remainderMarkUndoableUntil;

    private String clientName;
    private String clientPhone;

    @JsonProperty("isWalkin")
    private boolean isWalkin;

    private OffsetDateTime expiresAt;
    private OffsetDateTime cancelledAt;
    private String cancellationReason;

    private CancellationPolicyResponse cancellationPolicy;

    /** The last moment a cancellation still earns a refund. */
    private OffsetDateTime cancellationDeadline;

    /**
     * Tiyin that would come back if the player cancelled right now — the sum of
     * this booking's card payments inside the window, 0 past it. Computed by the
     * same code that performs the cancellation, so it is what they will get.
     */
    private Long refundIfCancelledNow;

    /** Only set on a cancellation response: the refund actually issued, in tiyin. */
    private Long refundAmount;
    /**
     * R44: the latest card payment of this booking was refused, and why:
     * {@code INSUFFICIENT_FUNDS}, {@code CARD_EXPIRED} or {@code CARD_DECLINED}. Absent
     * otherwise — including once a later payment went through.
     */
    private DeclineReason declineReason;
    /**
     * Where the booking's latest card payment stands: {@code paid}, {@code processing},
     * {@code declined} (exactly when {@link #declineReason} is present), {@code failed} or
     * {@code none} (no card payment). Always present.
     */
    private PaymentState paymentState;

    /**
     * Where the money given back for this booking stands, from its payment rows: {@code refunded}
     * (the provider gave it back), {@code in_progress} (asked for, no answer yet — the reconcile
     * job finishes it) or {@code failed} (the provider declined; an admin retries it or marks it
     * refunded by hand). The worst of them when there are several; absent when nothing was given
     * back or asked for. Every view.
     */
    private RefundState refundState;
    /** Tiyin: all the card money given back or being given back for this booking; with {@link #refundState}. */
    private Long refundTotal;

    public enum RefundState {
        REFUNDED, IN_PROGRESS, FAILED;

        @com.fasterxml.jackson.annotation.JsonValue
        public String getValue() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public enum PaymentState {
        PAID, PROCESSING, DECLINED, FAILED, NONE;

        @com.fasterxml.jackson.annotation.JsonValue
        public String getValue() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private OffsetDateTime createdAt;
}
