package uz.minipolya.minipolya_backend.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import uz.minipolya.minipolya_backend.entity.Payment;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A payment or a refund for the admin panel. Money is tiyin and negative on a refund;
 * {@code amount = ownerAmount + platformAmount}. {@code atmosFee} is what ATMOS was expected
 * to take ({@code card_fee_expected}); {@code providerCommission}
 * is what ATMOS reports having taken, absent until it does. Absent fields are omitted.
 * {@code linkedPayments} is only on the detail.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AdminPaymentResponse {

    private UUID id;
    private OffsetDateTime createdAt;

    /** The payer. */
    private UUID userId;
    private String userName;
    private String userPhone;

    private Payment.PaymentType paymentType;
    private UUID stadiumId;
    private String stadiumName;
    private UUID bookingId;
    private UUID gameId;

    private Long amount;
    private Long ownerAmount;
    private Long platformAmount;
    /** What ATMOS was expected to take when the payment was made (the card fee and rounding on rows from before the one-player-price rule). */
    private Long atmosFee;
    /** What the owner keeps after ATMOS; {@code ownerNet + platformNet + atmosFee = amount}. */
    private Long ownerNet;
    /** What the platform keeps after ATMOS: its fee part less ATMOS's rate on it. */
    private Long platformNet;
    /** What ATMOS takes of the owner's part ({@code ownerAmount − ownerNet}); 0 for cash. */
    private Long ownerAtmosFee;
    /** What ATMOS takes of the platform's part ({@code platformAmount − platformNet}); 0 for cash. */
    private Long platformAtmosFee;
    private Long providerCommission;

    /** A hold: when it lapses at the provider if nobody settles it (UTC). */
    private OffsetDateTime holdExpiresAt;
    /** A team-game payment: the team it belongs to, and its side ({@code a} / {@code b}). */
    private UUID gameTeamId;
    private uz.minipolya.minipolya_backend.entity.GameParticipant.Side teamSide;
    /** A team-game payment: the option its team chose ({@code minimum} / {@code full}); absent on older teams. */
    private uz.minipolya.minipolya_backend.entity.GameTeam.PaymentOption teamPaymentOption;
    private Integer commissionPercent;

    private Payment.Method method;
    private Payment.Provider provider;
    private String providerTxnId;
    private Payment.Status status;

    private String refundReason;
    private UUID refundOfPaymentId;

    /** A refund the provider declined: its error, for the admin. */
    private String failureReason;
    /** R44: a failed charge or hold the provider refused: why, in the player's terms. */
    private uz.minipolya.minipolya_backend.provider.DeclineReason declineReason;
    private Boolean refundedManually;
    private String manualRefundReason;

    private List<LinkedPayment> linkedPayments;

    /** A refund's original, or one of an original's refunds. */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class LinkedPayment {
        private UUID id;
        private Payment.PaymentType paymentType;
        private Long amount;
        private Payment.Status status;
        private Payment.Method method;
        private String providerTxnId;
        private OffsetDateTime createdAt;
    }
}
