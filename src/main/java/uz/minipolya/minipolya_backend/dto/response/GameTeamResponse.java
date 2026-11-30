package uz.minipolya.minipolya_backend.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.TeamLevel;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One team's money in a team-vs-team game. Every amount is tiyin.
 *
 * <p>{@code refundIfCancelledNow} comes from the same code that performs a real
 * cancellation, so the figure a leader is shown is the figure they would get.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class GameTeamResponse {

    private GameParticipant.Side side;
    private UUID teamId;
    private String teamName;
    /** Changeset 054: how seriously this team plays; absent when it has no level yet. */
    private TeamLevel teamLevel;
    private UUID leaderId;
    private String leaderName;

    /**
     * The breakdown of a team under the service-fee model (changeset 057): its half of the
     * pitch, the platform's fee F, and {@code totalAmount = pitchShare + serviceFee} (what it
     * pays altogether: {@code price + remainderAmount}). Absent on older teams.
     */
    private Long pitchShare;
    private Long serviceFee;
    private Long totalAmount;

    /** The fiscal receipt link of the team's latest card payment, when ATMOS returned one. */
    private String ofdUrl;

    /** What this team pays in the app on joining. */
    private Long price;

    /**
     * What this team owes (or owed, once {@code remainderStatus} is {@code paid}) after
     * joining — the same amount in the app or in cash.
     */
    private Long remainderAmount;

    /** {@code unpaid} or {@code paid}. */
    private String remainderStatus;

    /** T9: {@code minimum} or {@code full}, what the team chose on joining; absent on older games. */
    private String paymentOption;

    /** T9: player money this team has put in — held on its card or arrived (card or cash). */
    private Long paidAmount;

    /** T9: what this team still owes now: its {@code remainderAmount} while unpaid, else 0. */
    private Long remainingAmount;

    /** T9/T10: the owner's mark on the remainder, {@code cash_received} / {@code not_paid}; absent when none. */
    private String remainderMark;

    /** When the mark was set (UTC). */
    private OffsetDateTime remainderMarkedAt;

    /** Owner view only: until when the owner may undo the mark (the end of its Tashkent day). */
    private OffsetDateTime remainderMarkUndoableUntil;

    /** Everything this team has actually paid through the app so far. */
    private Long paidInApp;

    /**
     * What is on hold on this team's card right now: a hold that was created and is not yet
     * captured or released ({@code held}, or {@code capture_pending} while the capture is
     * asked for) and has not lapsed. 0 otherwise. Always present.
     */
    private Long heldAmount;

    /** Admin view only: the platform's fixed fee in this team's payment (what it nets). */
    private Long platformFee;
    /** Admin view only (T9): the owner's net part of this team's joining payment (M − fee, or half the price). */
    private Long ownerPart;
    /** Admin view only: the owner's advance in this team's payment, in the owner's terms. */
    private Long ownerAdvance;
    /** Admin view only: this team's remainder in the owner's terms. */
    private Long ownerRemainder;
    /** Admin view only: what the owner receives of this team's payments, after ATMOS. */
    private Long ownerReceives;
    /** Admin view only: what ATMOS takes of this team's card payments. */
    private Long atmosFee;

    /** The last moment this team can cancel and still get its money back. */
    private OffsetDateTime cancellationDeadline;

    /** Tiyin this team would get back if it cancelled right now; 0 if nothing. */
    private Long refundIfCancelledNow;
}
