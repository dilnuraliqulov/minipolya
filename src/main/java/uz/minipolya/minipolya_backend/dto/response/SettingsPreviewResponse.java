package uz.minipolya.minipolya_backend.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/**
 * {@code POST /api/admin/settings/preview}: what a settings change would do, computed with the
 * values the row would have afterwards. Nothing is saved. All amounts tiyin.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SettingsPreviewResponse {

    /** The values after the change (sent ones, the rest as they are now). */
    private long bookingServiceFee;
    private long teamGamePlatformFee;
    private long defaultMinBookingAmount;

    /** The example pitch price both examples use: 20 000 000 tiyin (200 000 so'm). */
    private long examplePitchPrice;

    /** An ordinary booking of the example price: {@code pitchPrice + serviceFee = total}. */
    private long exampleBookingTotal;

    /** One team's full payment on a game of the example price: {@code pitchPrice/2 + fee}. */
    private long exampleTeamShare;
    private long exampleTeamTotal;

    /** The default minimum is no longer above the new booking fee (bookings at default stadiums: full only). */
    private boolean defaultMinimumHiddenForBookings;

    /** The default minimum is no longer above the new team fee (team games at default stadiums: full only). */
    private boolean defaultMinimumHiddenForTeams;

    /**
     * Stadiums whose minimum (their own, or the default) was above the fee in force and would
     * no longer be: their minimum option is hidden until the minimum is raised.
     */
    private List<AffectedStadium> affectedStadiums;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AffectedStadium {
        private UUID id;
        private String name;
        private String status;
        /** The minimum in force (its own, or the default when {@code usesDefault}). */
        private long minBookingAmount;
        private boolean usesDefault;
        /** The booking minimum option would be hidden by this change. */
        private boolean bookingMinimumHidden;
        /** The team-game minimum option would be hidden by this change. */
        private boolean teamMinimumHidden;
    }
}
