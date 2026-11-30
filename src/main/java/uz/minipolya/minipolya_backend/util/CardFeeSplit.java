package uz.minipolya.minipolya_backend.util;

/**
 * How one card payment divides between the stadium owner and the platform. Every figure
 * is tiyin.
 *
 * <ul>
 *   <li>A payment that is all the owner's ({@link #toOwner}): a booking's remainder, a team's
 *       remainder, a booking made before the service-fee model.</li>
 *   <li>A payment carrying the platform's fee ({@link #withPlatformFee}): an ordinary
 *       booking's first payment (fee S), a team's joining payment (fee F), a friends-game
 *       share with a service fee. The platform's split is <b>exactly</b> the fee — nothing is
 *       grossed up — and the rest is the owner's. ATMOS takes its rate from <b>each</b>
 *       split, so each side bears its own card fee.</li>
 * </ul>
 *
 * {@code ownerAmount + platformAmount == playerAmount} always, and neither is negative.
 * Example: 205 000 so'm = owner 200 000 + platform 5 000; at 1.5 % ATMOS takes 3 000 + 75,
 * so the owner nets 197 000 and the platform 4 925.
 *
 * @param playerAmount   what the card is charged
 * @param ownerAmount    the owner's split
 * @param platformAmount the platform's split
 * @param atmosFee       what ATMOS is expected to take: its rate on each split
 */
public record CardFeeSplit(long playerAmount, long ownerAmount, long platformAmount, long atmosFee) {

    public CardFeeSplit {
        if (ownerAmount < 0 || platformAmount < 0) {
            throw new IllegalStateException("a split is negative: owner " + ownerAmount
                    + ", platform " + platformAmount);
        }
        if (ownerAmount + platformAmount != playerAmount) {
            throw new IllegalStateException("split does not add up: " + ownerAmount + " + " + platformAmount
                    + " != " + playerAmount);
        }
    }

    /** The whole payment to the owner: a remainder, a fee-free friends game, an older booking. */
    public static CardFeeSplit toOwner(long playerAmount, int cardFeeBps) {
        return new CardFeeSplit(playerAmount, playerAmount, 0, PriceCalculator.feeOf(playerAmount, cardFeeBps));
    }

    /**
     * The platform's fee as its own split — exactly {@code platformFee}, never more than the
     * payment — and the rest to the owner. A fee of 0 is {@link #toOwner}.
     */
    public static CardFeeSplit withPlatformFee(long playerAmount, long platformFee, int cardFeeBps) {
        if (platformFee <= 0) {
            return toOwner(playerAmount, cardFeeBps);
        }
        long platform = Math.min(platformFee, playerAmount);
        long owner = playerAmount - platform;
        return new CardFeeSplit(playerAmount, owner, platform,
                PriceCalculator.feeOf(owner, cardFeeBps) + PriceCalculator.feeOf(platform, cardFeeBps));
    }

    /** What the owner keeps of this payment once ATMOS has taken its fee. */
    public long ownerReceives(int cardFeeBps) {
        return PriceCalculator.netAfterFee(ownerAmount, cardFeeBps);
    }

    /** What the platform keeps of this payment once ATMOS has taken its fee. */
    public long platformReceives(int cardFeeBps) {
        return PriceCalculator.netAfterFee(platformAmount, cardFeeBps);
    }
}
