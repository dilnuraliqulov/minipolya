package uz.minipolya.minipolya_backend.util;

import org.springframework.stereotype.Component;
import uz.minipolya.minipolya_backend.entity.PricingRule;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * Pure, stateless price calculation. A booking is one hour, priced by the active rule
 * covering it on its local weekday; when none does, by the stadium's default
 * {@code pricePerHour}. All money is tiyin (1 so'm = 100 tiyin).
 */
@Component
public class PriceCalculator {

    /**
     * @param activeRules         active pricing rules for the stadium (any day)
     * @param workingDate         the hour's <b>working</b> date: the day whose opening
     *                            started it, whose weekday selects the rules. For an hour
     *                            after midnight that is the date before the one the hour
     *                            falls on, so Saturday's 00:00 slot uses Saturday's rules
     * @param startTime           the hour's local start (its own clock time)
     * @param defaultPricePerHour stadium fallback price when no rule covers the hour
     * @return the hour's price in tiyin
     */
    public long hourPrice(List<PricingRule> activeRules, LocalDate workingDate, LocalTime startTime,
                          long defaultPricePerHour) {
        return priceForHour(activeRules, toDayOfWeek(workingDate), startTime, defaultPricePerHour);
    }

    private long priceForHour(List<PricingRule> activeRules, int dayOfWeek, LocalTime slotStart, long defaultPrice) {
        if (activeRules != null) {
            for (PricingRule rule : activeRules) {
                if (rule.isActive()
                        && rule.getDayOfWeek() != null
                        && rule.getDayOfWeek() == dayOfWeek
                        && covers(rule, slotStart)) {
                    return rule.getPricePerHour();
                }
            }
        }
        return defaultPrice;
    }

    /** A rule covers an hour when its start lies within [rule.start, rule.end). */
    private boolean covers(PricingRule rule, LocalTime slotStart) {
        return !slotStart.isBefore(rule.getStartTime()) && slotStart.isBefore(rule.getEndTime());
    }

    // ---- Card fee ----

    /** Basis points in 100%. */
    public static final int BPS_SCALE = 10_000;

    /**
     * The <b>old</b> player price, used only to read rows made before the service-fee model
     * (changeset 057): a {@code net} booking with no stored card price, a team from before
     * changeset 052. Grossed up by the card fee and rounded up to {@code roundingStep}.
     * Nothing new is priced with it: since 057 the owner's price is shown exactly as set and
     * the platform's fee is a separate amount (see {@code CardPricing}).
     *
     * <pre>legacyPlayerAmount(net) = roundUp( ceil(net * 10000 / (10000 - bps)), step )</pre>
     *
     * @param net          tiyin, not negative
     * @param cardFeeBps   0..9999 (150 = 1.5%)
     * @param roundingStep tiyin, at least 1 (1 = no rounding)
     * @throws ArithmeticException rather than overflow silently (needs net above ~9×10^14 tiyin)
     */
    public static long legacyPlayerAmount(long net, int cardFeeBps, long roundingStep) {
        if (roundingStep < 1) {
            throw new IllegalArgumentException("roundingStep must be at least 1");
        }
        return roundUp(grossUp(net, cardFeeBps), roundingStep);
    }

    /**
     * {@code ceil(net * 10000 / (10000 - bps))}: the least amount that still leaves {@code net}
     * after the fee. Legacy only ({@link #legacyPlayerAmount}).
     */
    public static long grossUp(long net, int cardFeeBps) {
        if (net < 0) {
            throw new IllegalArgumentException("net must not be negative");
        }
        if (cardFeeBps < 0 || cardFeeBps >= BPS_SCALE) {
            throw new IllegalArgumentException("cardFeeBps must be 0..9999");
        }
        return Math.ceilDiv(Math.multiplyExact(net, BPS_SCALE), BPS_SCALE - cardFeeBps);
    }

    /** What ATMOS takes of one card split of {@code gross}: {@code gross - netAfterFee(gross)}. */
    public static long feeOf(long gross, int cardFeeBps) {
        return gross - netAfterFee(gross, cardFeeBps);
    }

    /**
     * What a recipient keeps of a card split of {@code gross} after ATMOS takes
     * {@code cardFeeBps} of it: {@code floor(gross * (10000 - bps) / 10000)}. The inverse of
     * {@link #grossUp}: {@code netAfterFee(grossUp(n)) == n} for every n.
     */
    public static long netAfterFee(long gross, int cardFeeBps) {
        if (cardFeeBps < 0 || cardFeeBps >= BPS_SCALE) {
            throw new IllegalArgumentException("cardFeeBps must be 0..9999");
        }
        return Math.floorDiv(Math.multiplyExact(gross, BPS_SCALE - cardFeeBps), BPS_SCALE);
    }

    /** The smallest multiple of {@code step} that is at least {@code amount}. */
    public static long roundUp(long amount, long step) {
        return Math.multiplyExact(Math.ceilDiv(amount, step), step);
    }

    /** Converts a date's weekday to the app convention: 0 = Monday .. 6 = Sunday. */
    public int toDayOfWeek(LocalDate date) {
        return date.getDayOfWeek().getValue() - 1;
    }
}
