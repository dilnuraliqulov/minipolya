package uz.minipolya.minipolya_backend.util;

import uz.minipolya.minipolya_backend.entity.GameParticipant.Side;
import uz.minipolya.minipolya_backend.entity.GameTeam;

/**
 * What one side of a team-vs-team game may pay. Every figure is tiyin; no gross-up and no
 * rounding anywhere.
 *
 * <ul>
 *   <li><b>full</b>: {@code P/2 + F} — the side's half of the pitch price {@code P} (the odd
 *       tiyin of an odd P goes to side B) plus the platform fee {@code F}. Splits: platform
 *       F, owner P/2.</li>
 *   <li><b>minimum</b>: {@code M}, the stadium's effective minimum, which <em>includes</em>
 *       F. Splits: platform F, owner {@code M − F}. The remainder {@code P/2 − (M − F)} is
 *       100 % the owner's.</li>
 * </ul>
 *
 * The minimum is offered only when {@code F < M < P/2 + F}; otherwise only full is, and
 * {@link #minimumUnavailableReason} says why.
 *
 * <p>Example (P = 200 000, M = 50 000, F = 25 000 so'm): full 125 000 (25 000 + 100 000);
 * minimum 50 000 (25 000 + 25 000), remainder 75 000.
 *
 * <p>Pure: the one place this arithmetic is expressed, used by the hold, the charge and the
 * quotes alike.
 *
 * @param pitchShare the side's half of the pitch price
 * @param fee        the per-team platform fee F
 */
public record TeamPaymentQuote(Side side,
                               long pitchShare,
                               long fee,
                               long minimumPrice,
                               long fullPrice,
                               boolean minimumOffered,
                               String minimumUnavailableReason) {

    /**
     * @param price            the pitch price for the whole game, owner's terms
     * @param effectiveMinimum the stadium's effective minimum (its own or the default); includes F
     * @param fee              the per-team platform fee F
     */
    public static TeamPaymentQuote of(long price, long effectiveMinimum, long fee, Side side) {
        long half = side == Side.B ? price - price / 2 : price / 2;
        long full = half + fee;
        String reason = MinimumReason.of(effectiveMinimum, fee, full);
        boolean offered = reason == null;
        return new TeamPaymentQuote(side, half, fee, offered ? effectiveMinimum : full, full, offered, reason);
    }

    /** What is left to pay after the minimum: {@code P/2 − (M − F)}; 0 when not offered. */
    public long minimumRemainder() {
        return fullPrice - minimumPrice;
    }

    /**
     * The requested option, or {@code FULL} when the minimum is not offered (also for a request
     * without one, which means minimum).
     */
    public Choice choose(GameTeam.PaymentOption requested) {
        GameTeam.PaymentOption option = requested != GameTeam.PaymentOption.FULL && minimumOffered
                ? GameTeam.PaymentOption.MINIMUM
                : GameTeam.PaymentOption.FULL;
        long joinPrice = option == GameTeam.PaymentOption.MINIMUM ? minimumPrice : fullPrice;
        return new Choice(option, fee, joinPrice - fee, fullPrice - joinPrice, joinPrice, fullPrice - joinPrice);
    }

    /**
     * One team's payment, decided.
     *
     * @param ownerAdvance   the owner's part of the joining payment ({@code join − F})
     * @param ownerRemainder the owner's part still owed (all of the remainder)
     * @param joinPrice      what the card is held or charged on joining
     * @param remainderPrice what is still owed (app or cash) — equal to {@code ownerRemainder}
     */
    public record Choice(GameTeam.PaymentOption option, long fee, long ownerAdvance, long ownerRemainder,
                         long joinPrice, long remainderPrice) {

        /** The joining payment's split: the platform's is exactly F, the rest is the owner's. */
        public CardFeeSplit joinSplit(int cardFeeBps) {
            return CardFeeSplit.withPlatformFee(joinPrice, fee, cardFeeBps);
        }
    }
}
