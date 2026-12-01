package uz.minipolya.minipolya_backend.util;

import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.entity.GameParticipant.Side;
import uz.minipolya.minipolya_backend.entity.GameTeam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The service-fee model (changeset 057): the owner's price shown as set, the platform's fee a
 * separate split, no gross-up and no rounding. Every acceptance number of the brief, in tiyin
 * (P = 200 000, M = 50 000, S = 5 000, F = 25 000 so'm; 1.5 % card fee).
 */
class ServiceFeeModelTest {

    private static final long SOM = 100L;
    private static final long P = 200_000 * SOM;
    private static final long M = 50_000 * SOM;
    private static final long S = 5_000 * SOM;
    private static final long F = 25_000 * SOM;
    private static final int BPS = 150;

    // ---- Ordinary booking ----

    @Test
    void aFullBookingIsThePriceAsSetPlusTheServiceFee() {
        BookingPaymentQuote quote = BookingPaymentQuote.of(P, M, S);
        CardFeeSplit split = CardFeeSplit.withPlatformFee(quote.dueNow(false), S, BPS);

        assertThat(quote.pitchPrice()).isEqualTo(200_000 * SOM);
        assertThat(quote.total()).isEqualTo(205_000 * SOM);
        assertThat(split.platformAmount()).isEqualTo(5_000 * SOM);
        assertThat(split.ownerAmount()).isEqualTo(200_000 * SOM);
    }

    @Test
    void aMinimumBookingIsMWithTheServiceFeeInsideAndTheRestIsTheOwners() {
        BookingPaymentQuote quote = BookingPaymentQuote.of(P, M, S);
        CardFeeSplit split = CardFeeSplit.withPlatformFee(quote.dueNow(true), S, BPS);

        assertThat(quote.minimumOffered()).isTrue();
        assertThat(quote.dueNow(true)).isEqualTo(50_000 * SOM);
        assertThat(split.platformAmount()).isEqualTo(5_000 * SOM);
        assertThat(split.ownerAmount()).isEqualTo(45_000 * SOM);
        assertThat(quote.minimumRemainder()).isEqualTo(155_000 * SOM);

        CardFeeSplit remainder = CardFeeSplit.toOwner(quote.minimumRemainder(), BPS);
        assertThat(remainder.ownerAmount()).isEqualTo(155_000 * SOM);
        assertThat(remainder.platformAmount()).isZero();
    }

    @Test
    void eachPartBearsItsOwnCardFee() {
        CardFeeSplit split = CardFeeSplit.withPlatformFee(205_000 * SOM, S, BPS);

        assertThat(split.ownerReceives(BPS)).isEqualTo(197_000 * SOM);   // 200 000 − 3 000
        assertThat(split.platformReceives(BPS)).isEqualTo(4_925 * SOM);  // 5 000 − 75
        assertThat(split.atmosFee()).isEqualTo(3_075 * SOM);
        assertThat(split.ownerReceives(BPS) + split.platformReceives(BPS) + split.atmosFee())
                .isEqualTo(split.playerAmount());
    }

    @Test
    void theBookingMinimumIsOfferedOnlyStrictlyBetweenTheFeeAndTheTotal() {
        assertThat(BookingPaymentQuote.of(P, S, S).minimumOffered()).isFalse();
        assertThat(BookingPaymentQuote.of(P, S, S).minimumUnavailableReason()).isEqualTo(MinimumReason.NOT_ABOVE_FEE);
        assertThat(BookingPaymentQuote.of(P, S + 1, S).minimumOffered()).isTrue();
        assertThat(BookingPaymentQuote.of(P, P + S - 1, S).minimumOffered()).isTrue();
        assertThat(BookingPaymentQuote.of(P, P + S, S).minimumOffered()).isFalse();
        assertThat(BookingPaymentQuote.of(P, P + S, S).minimumUnavailableReason())
                .isEqualTo(MinimumReason.NOT_BELOW_FULL);
        // Not offered: the minimum is the full amount, and asking for it charges in full.
        assertThat(BookingPaymentQuote.of(P, P + S, S).dueNow(true)).isEqualTo(P + S);
        assertThat(BookingPaymentQuote.of(P, P + S, S).minimumRemainder()).isZero();
    }

    @Test
    void aZeroServiceFeeIsAllTheOwners() {
        BookingPaymentQuote quote = BookingPaymentQuote.of(P, M, 0);
        CardFeeSplit split = CardFeeSplit.withPlatformFee(quote.total(), 0, BPS);

        assertThat(quote.total()).isEqualTo(P);
        assertThat(split.platformAmount()).isZero();
        assertThat(split.ownerAmount()).isEqualTo(P);
    }

    // ---- Team vs team ----

    @Test
    void aTeamsFullPaymentIsHalfThePitchPlusTheFee() {
        TeamPaymentQuote quote = TeamPaymentQuote.of(P, M, F, Side.A);
        TeamPaymentQuote.Choice full = quote.choose(GameTeam.PaymentOption.FULL);
        CardFeeSplit split = full.joinSplit(BPS);

        assertThat(quote.pitchShare()).isEqualTo(100_000 * SOM);
        assertThat(full.joinPrice()).isEqualTo(125_000 * SOM);
        assertThat(full.remainderPrice()).isZero();
        assertThat(split.platformAmount()).isEqualTo(25_000 * SOM);
        assertThat(split.ownerAmount()).isEqualTo(100_000 * SOM);
    }

    @Test
    void aTeamsMinimumIsMWithTheFeeInside() {
        TeamPaymentQuote.Choice minimum = TeamPaymentQuote.of(P, M, F, Side.B).choose(GameTeam.PaymentOption.MINIMUM);
        CardFeeSplit split = minimum.joinSplit(BPS);

        assertThat(minimum.joinPrice()).isEqualTo(50_000 * SOM);
        assertThat(split.platformAmount()).isEqualTo(25_000 * SOM);
        assertThat(split.ownerAmount()).isEqualTo(25_000 * SOM);
        assertThat(minimum.remainderPrice()).isEqualTo(75_000 * SOM);
        assertThat(minimum.ownerRemainder()).isEqualTo(75_000 * SOM);   // 100 % the owner's
        assertThat(minimum.ownerAdvance()).isEqualTo(25_000 * SOM);
    }

    @Test
    void theTeamMinimumIsOfferedOnlyStrictlyBetweenTheFeeAndTheFullShare() {
        assertThat(TeamPaymentQuote.of(P, F, F, Side.A).minimumOffered()).isFalse();
        assertThat(TeamPaymentQuote.of(P, F, F, Side.A).minimumUnavailableReason())
                .isEqualTo(MinimumReason.NOT_ABOVE_FEE);
        assertThat(TeamPaymentQuote.of(P, F + 1, F, Side.A).minimumOffered()).isTrue();
        assertThat(TeamPaymentQuote.of(P, P / 2 + F - 1, F, Side.A).minimumOffered()).isTrue();
        assertThat(TeamPaymentQuote.of(P, P / 2 + F, F, Side.A).minimumOffered()).isFalse();
        assertThat(TeamPaymentQuote.of(P, P / 2 + F, F, Side.A).minimumUnavailableReason())
                .isEqualTo(MinimumReason.NOT_BELOW_FULL);
        // The case that made teams "full only" so often: a 150 000 pitch, a 100 000 minimum.
        assertThat(TeamPaymentQuote.of(150_000 * SOM, 100_000 * SOM, F, Side.A).minimumOffered()).isFalse();
    }

    @Test
    void aMinimumRequestWhereNoneIsOfferedIsFull() {
        TeamPaymentQuote.Choice choice = TeamPaymentQuote.of(P, P, F, Side.A).choose(GameTeam.PaymentOption.MINIMUM);
        assertThat(choice.option()).isEqualTo(GameTeam.PaymentOption.FULL);
        assertThat(choice.joinPrice()).isEqualTo(125_000 * SOM);
    }

    @Test
    void absentMeansMinimum() {
        assertThat(TeamPaymentQuote.of(P, M, F, Side.A).choose(null).option()).isEqualTo(GameTeam.PaymentOption.MINIMUM);
    }

    @Test
    void sideBGetsTheOddTiyinOfAnOddPrice() {
        long odd = P + 1;
        assertThat(TeamPaymentQuote.of(odd, M, F, Side.A).pitchShare()).isEqualTo(P / 2);
        assertThat(TeamPaymentQuote.of(odd, M, F, Side.B).pitchShare()).isEqualTo(P / 2 + 1);
        assertThat(TeamPaymentQuote.of(odd, M, F, Side.A).pitchShare() + TeamPaymentQuote.of(odd, M, F, Side.B).pitchShare())
                .isEqualTo(odd);
    }

    @Test
    void theMoneyRulesHoldForManyPricesMinimumsAndFees() {
        for (long price = 0; price <= 80_000_000L; price += 1_234_567L) {
            for (long minimum = 100_000L; minimum <= 30_000_000L; minimum += 2_777_777L) {
                for (long fee : new long[] {0L, 500_000L, 2_500_000L, 7_000_000L}) {
                    for (Side side : Side.values()) {
                        TeamPaymentQuote quote = TeamPaymentQuote.of(price, minimum, fee, side);
                        assertThat(quote.minimumOffered()).isEqualTo(fee < minimum && minimum < quote.fullPrice());
                        for (GameTeam.PaymentOption option : GameTeam.PaymentOption.values()) {
                            TeamPaymentQuote.Choice choice = quote.choose(option);
                            CardFeeSplit split = choice.joinSplit(BPS);
                            // The player pays exactly the amounts; the platform gets exactly F.
                            assertThat(choice.joinPrice() + choice.remainderPrice()).isEqualTo(quote.fullPrice());
                            assertThat(split.platformAmount()).isEqualTo(Math.min(fee, choice.joinPrice()));
                            assertThat(split.ownerAmount() + choice.remainderPrice()).isEqualTo(quote.pitchShare());
                        }
                    }
                    BookingPaymentQuote booking = BookingPaymentQuote.of(price, minimum, fee);
                    assertThat(booking.minimumOffered()).isEqualTo(fee < minimum && minimum < price + fee);
                    for (boolean asked : new boolean[] {true, false}) {
                        CardFeeSplit first = CardFeeSplit.withPlatformFee(booking.dueNow(asked), fee, BPS);
                        long rest = booking.total() - booking.dueNow(asked);
                        // The owner ends up with exactly P, the platform exactly S.
                        assertThat(first.ownerAmount() + rest).isEqualTo(price);
                        assertThat(first.platformAmount()).isEqualTo(Math.min(fee, booking.dueNow(asked)));
                    }
                }
            }
        }
    }

    // ---- The split itself ----

    @Test
    void theCardFeeIsItsRateOnEachSplitRoundedPerSplit() {
        assertThat(PriceCalculator.feeOf(20_000_000L, BPS)).isEqualTo(300_000L);
        assertThat(PriceCalculator.feeOf(500_000L, BPS)).isEqualTo(7_500L);
        assertThat(PriceCalculator.feeOf(1L, BPS)).isEqualTo(1L);   // floor of what is kept
        assertThat(PriceCalculator.feeOf(0L, BPS)).isZero();
    }

    @Test
    void aSplitThatDoesNotAddUpOrIsNegativeCannotExist() {
        assertThatThrownBy(() -> new CardFeeSplit(100, 60, 30, 0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new CardFeeSplit(100, 110, -10, 0)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void thePlatformNeverTakesMoreThanThePayment() {
        CardFeeSplit split = CardFeeSplit.withPlatformFee(300_000L, S, BPS);
        assertThat(split.platformAmount()).isEqualTo(300_000L);
        assertThat(split.ownerAmount()).isZero();
    }

    // ---- The old conversion, kept only to read old rows ----

    @Test
    void theLegacyConversionIsUnchangedForOldRows() {
        assertThat(PriceCalculator.legacyPlayerAmount(15_000_000L, BPS, 500_000L)).isEqualTo(15_500_000L);
        assertThat(PriceCalculator.legacyPlayerAmount(20_000_000L, BPS, 10_000L)).isEqualTo(20_310_000L);
        assertThat(PriceCalculator.netAfterFee(PriceCalculator.grossUp(12_345_678L, BPS), BPS)).isEqualTo(12_345_678L);
    }
}
