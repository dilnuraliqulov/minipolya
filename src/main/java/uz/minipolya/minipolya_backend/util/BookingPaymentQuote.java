package uz.minipolya.minipolya_backend.util;

/**
 * What an ordinary booking of one hour costs and how it may be paid. Every figure is tiyin;
 * no gross-up and no rounding anywhere.
 *
 * <ul>
 *   <li><b>full</b>: {@code P + S} now — the owner's price P exactly as set, plus the
 *       platform's service fee S. Splits: platform S, owner P.</li>
 *   <li><b>minimum</b>: {@code M} now, M the stadium's effective minimum, which
 *       <em>includes</em> S. Splits: platform S, owner {@code M − S}. The remainder
 *       {@code P − (M − S)} is 100 % the owner's (card later, or cash).</li>
 * </ul>
 *
 * The minimum is offered only when {@code S < M < P + S}; otherwise only full is, and
 * {@link #minimumUnavailableReason} says why.
 *
 * <p>Example (P = 200 000, M = 50 000, S = 5 000 so'm): full 205 000; minimum 50 000,
 * remainder 155 000.
 *
 * @param pitchPrice the owner's price P
 * @param serviceFee the platform's service fee S
 */
public record BookingPaymentQuote(long pitchPrice,
                                  long serviceFee,
                                  long minimumAmount,
                                  boolean minimumOffered,
                                  String minimumUnavailableReason) {

    public static BookingPaymentQuote of(long pitchPrice, long effectiveMinimum, long serviceFee) {
        long total = pitchPrice + serviceFee;
        String reason = MinimumReason.of(effectiveMinimum, serviceFee, total);
        boolean offered = reason == null;
        return new BookingPaymentQuote(pitchPrice, serviceFee, offered ? effectiveMinimum : total, offered, reason);
    }

    /** What the player pays altogether: {@code P + S}. */
    public long total() {
        return pitchPrice + serviceFee;
    }

    /** What the card is charged now for this option (a minimum not offered is full). */
    public long dueNow(boolean minimumRequested) {
        return minimumRequested && minimumOffered ? minimumAmount : total();
    }

    /** What is left after the minimum: {@code P − (M − S)}; 0 when not offered. */
    public long minimumRemainder() {
        return total() - minimumAmount;
    }
}
