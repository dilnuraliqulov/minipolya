package uz.minipolya.minipolya_backend.provider.fake;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.support.DatabaseTest;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The service-fee model end to end through the fake provider: the brief's acceptance numbers
 * for an ordinary booking (P = 200 000, M = 50 000, S = 5 000 so'm), the fee frozen on each
 * booking across a settings change, the settings being an admin's alone and audited, and a
 * refund reversing every part.
 */
@DatabaseTest
class ServiceFeeFlowTest extends FakeProviderFlowSupport {

    private static final long P = 20_000_000L;   // the Flow Arena's hour, as the owner set it

    @Test
    void aFullBookingIsThePricePlusTheFeeAndRefundsBothPartsInFull() throws Exception {
        User player = data.user("Fee Full");
        UUID card = addCard(player, "8600123412341234");

        UUID bookingId = bookingId(book(player, card, "FULL", slot(3, 18))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.price").value(20_500_000))
                .andExpect(jsonPath("$.data.pitchPrice").value(20_000_000))
                .andExpect(jsonPath("$.data.serviceFee").value(500_000))
                .andExpect(jsonPath("$.data.paidAmount").value(20_500_000))
                .andExpect(jsonPath("$.data.remainingAmount").value(0))
                .andExpect(jsonPath("$.data.atmosFee").doesNotExist())
                .andExpect(jsonPath("$.data.ownerReceives").doesNotExist()));
        Payment paid = onlyPayment(bookingId, Payment.PaymentType.BOOKING);
        assertThat(paid.getAmount()).isEqualTo(20_500_000L);
        assertThat(paid.getOwnerAmount()).isEqualTo(20_000_000L);
        assertThat(paid.getPlatformAmount()).isEqualTo(500_000L);
        assertThat(paid.getCardFeeExpected()).isEqualTo(300_000L + 7_500L);   // 3 000 + 75 so'm
        assertThat(paid.getProviderSuccessTxnIds().split(",")).hasSize(2);
        assertThat(balance(card)).isEqualTo(START - 20_500_000L);

        // The owner sees what they get after ATMOS's fee on their part: 197 000 so'm.
        mvc.perform(get("/api/owner/stadiums/" + stadium.getId() + "/bookings").header("Authorization", data.bearer(owner)))
                .andExpect(jsonPath("$.data.content[0].ownerPrice").value(20_000_000))
                .andExpect(jsonPath("$.data.content[0].ownerReceives").value(19_700_000));

        // The admin's "Taqsimot", per part: owner 200 000 − 3 000, platform 5 000 − 75.
        User admin = data.admin("Fee Split Admin");
        mvc.perform(get("/api/admin/payments/" + paid.getId()).header("Authorization", data.bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerAmount").value(20_000_000))
                .andExpect(jsonPath("$.data.platformAmount").value(500_000))
                .andExpect(jsonPath("$.data.ownerNet").value(19_700_000))
                .andExpect(jsonPath("$.data.platformNet").value(492_500))
                .andExpect(jsonPath("$.data.ownerAtmosFee").value(300_000))
                .andExpect(jsonPath("$.data.platformAtmosFee").value(7_500))
                .andExpect(jsonPath("$.data.atmosFee").value(307_500));

        // Cancelled before the deadline: everything paid by card, the service fee included.
        mvc.perform(post("/api/bookings/" + bookingId + "/cancel").header("Authorization", data.bearer(player))
                        .param("reason", "plans changed"))
                .andExpect(status().isOk());
        assertThat(balance(card)).isEqualTo(START);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fake_payment_reverses WHERE transaction_id = ANY "
                + "(string_to_array(?, ','))", Integer.class, paid.getProviderSuccessTxnIds())).isEqualTo(2);
    }

    @Test
    void aMinimumBookingIsFiftyThousandAndTheRestIsAllTheOwners() throws Exception {
        User player = data.user("Fee Minimum");
        UUID card = addCard(player, "8600123412345678");

        UUID bookingId = bookingId(book(player, card, "MINIMUM", slot(3, 19))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paidAmount").value(5_000_000))
                .andExpect(jsonPath("$.data.remainingAmount").value(15_500_000)));
        Payment first = onlyPayment(bookingId, Payment.PaymentType.BOOKING);
        assertThat(first.getPlatformAmount()).isEqualTo(500_000L);
        assertThat(first.getOwnerAmount()).isEqualTo(4_500_000L);

        mvc.perform(post("/api/bookings/" + bookingId + "/pay-remainder").header("Authorization", data.bearer(player))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + card + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentStatus").value("paid"));
        Payment rest = onlyPayment(bookingId, Payment.PaymentType.REMAINDER);
        assertThat(rest.getAmount()).isEqualTo(15_500_000L);
        assertThat(rest.getOwnerAmount()).isEqualTo(15_500_000L);
        assertThat(rest.getPlatformAmount()).isZero();
        assertThat(balance(card)).isEqualTo(START - 20_500_000L);
    }

    @Test
    void theFeeIsFrozenOnEachBookingAcrossASettingsChange() throws Exception {
        User admin = data.admin("Fee Admin");
        User player = data.user("Fee Frozen");
        UUID card = addCard(player, "8600123499990000");
        UUID before = bookingId(book(player, card, "MINIMUM", slot(4, 18)).andExpect(status().isOk()));

        mvc.perform(put("/api/admin/settings").header("Authorization", data.bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"bookingServiceFee\":700000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookingServiceFee").value(700_000));

        // The old booking keeps its S: the same total, the same remainder.
        Booking old = bookings.findById(before).orElseThrow();
        assertThat(old.getServiceFee()).isEqualTo(500_000L);
        mvc.perform(get("/api/bookings/" + before).header("Authorization", data.bearer(player)))
                .andExpect(jsonPath("$.data.price").value(20_500_000))
                .andExpect(jsonPath("$.data.serviceFee").value(500_000))
                .andExpect(jsonPath("$.data.remainingAmount").value(15_500_000));

        // A new booking carries the new fee: 200 000 + 7 000.
        UUID after = bookingId(book(player, card, "FULL", slot(4, 19))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.price").value(20_700_000))
                .andExpect(jsonPath("$.data.serviceFee").value(700_000)));
        assertThat(onlyPayment(after, Payment.PaymentType.BOOKING).getPlatformAmount()).isEqualTo(700_000L);

        // And the old booking's remainder is still the owner's 155 000, at the old terms.
        mvc.perform(post("/api/bookings/" + before + "/pay-remainder").header("Authorization", data.bearer(player))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + card + "\"}"))
                .andExpect(status().isOk());
        assertThat(onlyPayment(before, Payment.PaymentType.REMAINDER).getAmount()).isEqualTo(15_500_000L);
    }

    @Test
    void onlyAnAdminChangesTheFeesAndEveryChangeIsAudited() throws Exception {
        User player = data.user("Fee Not Admin");
        User admin = data.admin("Fee Auditor");

        mvc.perform(put("/api/admin/settings").header("Authorization", data.bearer(player))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"bookingServiceFee\":700000}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/settings/preview").header("Authorization", data.bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"bookingServiceFee\":700000}"))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/admin/settings/preview").header("Authorization", data.bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"bookingServiceFee\":700000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.exampleBookingTotal").value(20_700_000));
        mvc.perform(get("/api/admin/settings").header("Authorization", data.bearer(admin)))
                .andExpect(jsonPath("$.data.bookingServiceFee").value(500_000))      // the preview saved nothing
                .andExpect(jsonPath("$.data.paymentRoundingStep").doesNotExist());

        mvc.perform(put("/api/admin/settings").header("Authorization", data.bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookingServiceFee\":700000,\"teamGamePlatformFee\":3000000}"))
                .andExpect(status().isOk());

        String log = mvc.perform(get("/api/admin/audit-log").header("Authorization", data.bearer(admin))
                        .param("action", "SETTINGS_CHANGED"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(log, "$.data.content[0].actor.name")).isEqualTo("Fee Auditor");
        assertThat(JsonPath.<java.util.List<String>>read(log, "$.data.content[0].changes[*].field"))
                .containsExactly("bookingServiceFee", "teamGamePlatformFee");
        assertThat(((Number) JsonPath.read(log, "$.data.content[0].changes[0].oldValue")).longValue())
                .isEqualTo(500_000L);
        assertThat(((Number) JsonPath.read(log, "$.data.content[0].changes[0].newValue")).longValue())
                .isEqualTo(700_000L);
    }

    @Test
    void theSlotOffersOnlyFullWhenTheMinimumIsNotAboveTheFee() throws Exception {
        stadium.setMinBookingAmount(P + 500_000L);   // at P + S: it would be the whole price
        stadiums.save(stadium);

        String day = slot(5, 18).atZoneSameInstant(TASHKENT).toLocalDate().toString();
        mvc.perform(get("/api/stadiums/" + stadium.getId() + "/availability").param("date", day))
                .andExpect(jsonPath("$.data.slots[?(@.status == 'free')].depositAmount").isEmpty())
                .andExpect(jsonPath("$.data.slots[?(@.status == 'free')].minimumUnavailableReason")
                        .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("minimum_not_below_full"))));
    }
}
