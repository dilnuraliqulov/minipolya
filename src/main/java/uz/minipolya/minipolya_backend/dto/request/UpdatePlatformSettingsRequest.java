package uz.minipolya.minipolya_backend.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Partial update of the platform settings — every field is optional and only
 * non-null values are applied. Ranges are checked in
 * {@link uz.minipolya.minipolya_backend.service.PlatformSettingsService} rather
 * than with bean validation, so that the message names the offending field and
 * nothing is written when one value is rejected.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdatePlatformSettingsRequest {

    /**
     * "Xizmat haqi (oddiy bron)": the platform's service fee S on an ordinary booking. Tiyin,
     * whole so'm, 0..10 000 000 (100 000 so'm).
     */
    private Long bookingServiceFee;

    /**
     * "Jamoaviy oʻyin xizmat haqi (har bir jamoa)": the fee F per team. Tiyin, whole so'm,
     * 0..10 000 000 (100 000 so'm).
     */
    private Long teamGamePlatformFee;

    /** Tiyin, not negative. */
    private Long casualGameServiceFee;

    /** Basis points, 0..1000 (150 = 1.5%). */
    private Integer cardFeeBps;

    /**
     * Tiyin, whole so'm, more than 0: the minimum booking amount of every stadium without its
     * own (T1). It includes the fee; at or below a fee, that fee's minimum option is hidden.
     * (There is no rounding step any more: an old client's {@code paymentRoundingStep} is ignored.)
     */
    private Long defaultMinBookingAmount;

    /**
     * The card-payment kill switch: false refuses every new card payment and card binding
     * with 409 {@code CARD_PAYMENTS_DISABLED}; payments already under way still finish.
     */
    private Boolean cardPaymentsEnabled;
}
