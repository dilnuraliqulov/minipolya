package uz.minipolya.minipolya_backend.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Platform-wide money settings. Fees are tiyin, each a separate amount on top of the owner's
 * price (no gross-up, no rounding).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlatformSettingsResponse {

    private UUID id;
    /** S: the service fee on an ordinary booking. */
    private long bookingServiceFee;
    /** F: the fee per team on a team game. */
    private long teamGamePlatformFee;
    private long casualGameServiceFee;
    /** Basis points: 150 = 1.5%. */
    private int cardFeeBps;
    /** Tiyin (owner's terms): the minimum booking amount of every stadium without its own. */
    private long defaultMinBookingAmount;
    /** The card-payment kill switch: false = no new card payment or card binding starts. */
    private boolean cardPaymentsEnabled;
    private OffsetDateTime updatedAt;
}
