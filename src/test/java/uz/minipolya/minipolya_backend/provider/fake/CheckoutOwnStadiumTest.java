package uz.minipolya.minipolya_backend.provider.fake;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.support.DatabaseTest;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Mini App's checkout "Toʻlash" sends exactly one request:
 * {@code POST /api/bookings {stadiumId, startsAt, cardId, paymentOption}}. This is that
 * request, as a player and as the stadium's own owner (the staging "no permission" bug:
 * an owner trying their own pitch in the player flow).
 */
@DatabaseTest
@ExtendWith(OutputCaptureExtension.class)
class CheckoutOwnStadiumTest extends FakeProviderFlowSupport {

    @Test
    void aPlayerCheckoutCreatesAndChargesTheBooking() throws Exception {
        User player = data.user("Checkout Player");
        UUID card = addCard(player, "5614688715378807");

        book(player, card, "MINIMUM", slot(3, 10))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("confirmed"))
                .andExpect(jsonPath("$.data.paymentStatus").value("partially_paid"));
    }

    @Test
    void theOwnerCheckingOutTheirOwnStadiumGetsACoded403AndNothingIsCreatedOrCharged(CapturedOutput output)
            throws Exception {
        UUID card = addCard(owner, "8600123412345678");
        long before = bookings.count();

        book(owner, card, "MINIMUM", slot(3, 11))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("OWN_STADIUM"))
                .andExpect(jsonPath("$.message").value(
                        "Bu sizning maydoningiz. Uni band qilish uchun ega rejimida qoʻlda bron qoʻshing"));

        assertThat(bookings.count()).isEqualTo(before);
        assertThat(balance(card)).isEqualTo(START);
        // The 403 is logged with method, path and user — and never the token.
        assertThat(output.getOut())
                .contains("403 Forbidden: POST /api/bookings userId=" + owner.getId())
                .doesNotContain(data.bearer(owner).substring("Bearer ".length()));
    }
}
