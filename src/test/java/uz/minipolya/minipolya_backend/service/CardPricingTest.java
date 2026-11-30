package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.GameParticipant.Side;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.PlatformSettings;
import uz.minipolya.minipolya_backend.util.CardFeeSplit;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** CardPricing applies the settings in force; every booking and team keeps the fee frozen on it. */
class CardPricingTest {

    private final CardPricing pricing = CardPricing.withDefaults();

    @Test
    void theDefaultsAreTheBriefs() {
        PlatformSettings defaults = PlatformSettings.builder().build();
        assertThat(defaults.getBookingServiceFee()).isEqualTo(500_000L);       // 5 000 so'm
        assertThat(defaults.getTeamGamePlatformFee()).isEqualTo(2_500_000L);   // 25 000 so'm
        assertThat(defaults.getDefaultMinBookingAmount()).isEqualTo(5_000_000L);
        assertThat(defaults.getCardFeeBps()).isEqualTo(150);
    }

    @Test
    void theOwnersPriceIsShownExactlyAsSet() {
        for (long price : new long[] {0L, 1L, 15_000_000L, 20_000_000L, 19_712_345L}) {
            assertThat(pricing.playerAmount(price)).isEqualTo(price);
            assertThat(pricing.maxNetFor(price)).isEqualTo(price);
        }
    }

    @Test
    void aBookingQuoteUsesTheServiceFeeInForce() {
        var quote = pricing.bookingQuote(20_000_000L, null);
        assertThat(quote.total()).isEqualTo(20_500_000L);
        assertThat(quote.minimumAmount()).isEqualTo(5_000_000L);
        assertThat(quote.minimumRemainder()).isEqualTo(15_500_000L);
    }

    @Test
    void theFirstPaymentSplitReadsTheFeeFrozenOnTheBookingNotTheSetting() {
        AtomicReference<PlatformSettings> live = new AtomicReference<>(PlatformSettings.builder().build());
        CardPricing current = new CardPricing(live::get);
        Booking booking = Booking.builder().price(20_000_000L).serviceFee(500_000L).cardPrice(20_500_000L).build();

        live.set(PlatformSettings.builder().bookingServiceFee(700_000L).build());
        CardFeeSplit split = current.bookingFirstSplit(booking, 20_500_000L);

        assertThat(split.platformAmount()).isEqualTo(500_000L);
        assertThat(split.ownerAmount()).isEqualTo(20_000_000L);
        // A new booking now carries the new fee.
        assertThat(current.bookingQuote(20_000_000L, null).total()).isEqualTo(20_700_000L);
    }

    @Test
    void aBookingFromBeforeTheModelIsAllTheOwners() {
        Booking old = Booking.builder().price(15_000_000L).cardPrice(15_500_000L).build();
        CardFeeSplit split = pricing.bookingFirstSplit(old, 5_500_000L);
        assertThat(split.platformAmount()).isZero();
        assertThat(split.ownerAmount()).isEqualTo(5_500_000L);
    }

    @Test
    void aRemainderIsAllTheOwners() {
        var split = pricing.toOwner(15_500_000L);
        assertThat(split.ownerAmount()).isEqualTo(15_500_000L);
        assertThat(split.platformAmount()).isZero();
    }

    @Test
    void theStadiumsOwnMinimumIsKeptEvenAtOrBelowAFee() {
        assertThat(pricing.effectiveMinimum(null)).isEqualTo(5_000_000L);
        assertThat(pricing.effectiveMinimum(0L)).isEqualTo(5_000_000L);
        assertThat(pricing.effectiveMinimum(2_000_000L)).isEqualTo(2_000_000L);
        // ... and the team quote then offers only full, saying why.
        var quote = pricing.teamQuote(20_000_000L, 2_000_000L, Side.A);
        assertThat(quote.minimumOffered()).isFalse();
        assertThat(quote.minimumUnavailableReason()).isEqualTo("minimum_not_above_fee");
    }

    @Test
    void aTeamsJoinSplitUsesItsFrozenFee() {
        GameTeam team = GameTeam.builder().feeAmount(2_500_000L).serviceFee(2_500_000L)
                .joinPrice(5_000_000L).remainderPrice(7_500_000L).build();
        CardFeeSplit split = pricing.joinSplit(team);
        assertThat(split.platformAmount()).isEqualTo(2_500_000L);
        assertThat(split.ownerAmount()).isEqualTo(2_500_000L);
        assertThat(pricing.teamRemainderSplit(team).ownerAmount()).isEqualTo(7_500_000L);
    }

    @Test
    void oldRowsAreReadWithTheOldConversion() {
        Booking walkIn = Booking.builder().price(15_000_000L).isWalkin(true).build();
        Booking net = Booking.builder().price(15_000_000L).pricingModel(Booking.PricingModel.NET).build();
        Booking stored = Booking.builder().price(15_000_000L).cardPrice(15_500_000L).build();
        GameTeam before052 = GameTeam.builder().feeAmount(2_500_000L).advanceAmount(2_500_000L)
                .remainderAmount(7_500_000L).build();

        assertThat(pricing.playerPrice(walkIn)).isEqualTo(15_000_000L);
        assertThat(pricing.playerPrice(net)).isEqualTo(15_500_000L);
        assertThat(pricing.playerPrice(stored)).isEqualTo(15_500_000L);
        assertThat(pricing.teamJoinPrice(before052)).isEqualTo(5_500_000L);
        assertThat(pricing.teamRemainderPrice(before052)).isEqualTo(8_000_000L);
    }
}
