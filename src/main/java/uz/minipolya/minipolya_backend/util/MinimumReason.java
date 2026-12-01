package uz.minipolya.minipolya_backend.util;

/**
 * Why the minimum payment is not offered, as a stable code the apps translate into one line.
 * The minimum M includes the platform's fee, so it is offered only when
 * {@code fee < M < full}: above the fee (or the owner would get nothing now) and below the
 * full amount (or it would not be a part payment).
 */
public final class MinimumReason {

    /** M is at or below the fee: paying it would leave the owner nothing now. */
    public static final String NOT_ABOVE_FEE = "minimum_not_above_fee";

    /** M is at or above the full amount: the minimum would be the whole price. */
    public static final String NOT_BELOW_FULL = "minimum_not_below_full";

    private MinimumReason() {
    }

    /** {@code null} when the minimum is offered, otherwise the reason it is not. */
    public static String of(long minimum, long fee, long full) {
        if (minimum <= fee) {
            return NOT_ABOVE_FEE;
        }
        if (minimum >= full) {
            return NOT_BELOW_FULL;
        }
        return null;
    }
}
