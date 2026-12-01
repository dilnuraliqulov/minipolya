package uz.minipolya.minipolya_backend.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * T7: what a team may pay for one side of a team game, in player amounts (tiyin) only —
 * {@code GET /api/stadiums/{id}/team-game-quote} (creating) and
 * {@code GET /api/games/{id}/join-quote} (joining). {@code minimum} is listed only when the
 * stadium offers it; {@code full} always, last.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class TeamGameQuoteResponse {

    private List<Option> options;

    /** This side's half of the pitch price (P/2; side B gets the odd tiyin). */
    private Long pitchShare;

    /** The platform's fee per team (F) in force now. */
    private Long serviceFee;

    /** The full payment: {@code pitchShare + serviceFee}. */
    private Long totalAmount;

    /**
     * Why only full is offered: {@code minimum_not_above_fee} / {@code minimum_not_below_full};
     * absent when the minimum is offered.
     */
    private String minimumUnavailableReason;

    /** The last moment the team could cancel and still get its money back. */
    private OffsetDateTime cancellationDeadline;

    /** One choice: {@code option} ("minimum" / "full"), what is paid now, and what is left after it. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Option {
        private String option;
        private long amount;
        private long remainderAmount;
    }
}
