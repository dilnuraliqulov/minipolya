package uz.minipolya.minipolya_backend.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

/** CARD_PAYMENTS_DISABLED and OWNER_NOT_READY: 409s in the user's language; anything unknown is uz. */
class CardPaymentErrorsTest {

    @Test
    void cardPaymentsDisabledSpeaksTheUsersLanguage() {
        assertThat(new CardPaymentsDisabledException("uz").getMessage())
                .isEqualTo("Karta orqali toʻlov hozircha oʻchirilgan. Keyinroq urinib koʻring");
        assertThat(new CardPaymentsDisabledException("ru").getMessage())
                .isEqualTo("Оплата картой временно отключена. Попробуйте позже");
        assertThat(new CardPaymentsDisabledException("en").getMessage())
                .isEqualTo("Card payments are switched off for now. Please try again later");
        CardPaymentsDisabledException fallback = new CardPaymentsDisabledException(null);
        assertThat(fallback.getMessage()).isEqualTo(new CardPaymentsDisabledException("uz").getMessage());
        assertThat(fallback.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(fallback.getCode()).isEqualTo("CARD_PAYMENTS_DISABLED");
    }

    @Test
    void ownerNotReadySpeaksTheUsersLanguage() {
        assertThat(new OwnerNotReadyException("uz").getMessage())
                .isEqualTo("Bu maydon hozircha karta orqali toʻlov qabul qila olmaydi. Keyinroq urinib koʻring");
        assertThat(new OwnerNotReadyException("ru").getMessage())
                .isEqualTo("Эта площадка пока не может принимать оплату картой. Попробуйте позже");
        assertThat(new OwnerNotReadyException("en").getMessage())
                .isEqualTo("This pitch cannot take card payments yet. Please try again later");
        OwnerNotReadyException fallback = new OwnerNotReadyException("de");
        assertThat(fallback.getMessage()).isEqualTo(new OwnerNotReadyException("uz").getMessage());
        assertThat(fallback.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(fallback.getCode()).isEqualTo("OWNER_NOT_READY");
    }
}
