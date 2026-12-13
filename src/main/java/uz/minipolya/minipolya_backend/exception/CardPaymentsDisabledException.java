package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;
import uz.minipolya.minipolya_backend.telegram.BotTexts;

/**
 * 409 {@code CARD_PAYMENTS_DISABLED}: the card-payment kill switch
 * ({@code platform_settings.card_payments_enabled}) is off, so no new card payment and no
 * card binding may start. Thrown before any row is written or any provider call is made —
 * never a 502, and never a pending booking left to expire.
 *
 * <p>The message is in the user's language (uz / ru / en, key
 * {@code error.card_payments_disabled} of the bot texts).
 */
public class CardPaymentsDisabledException extends CodedApiException {

    public static final String CODE = "CARD_PAYMENTS_DISABLED";
    static final String TEXT_KEY = "error.card_payments_disabled";

    /** The bot texts, read once: this exception is thrown from services built by hand in tests too. */
    private static final class Texts {
        private static final BotTexts INSTANCE = new BotTexts();
    }

    /** @param language the user's saved language; anything else means uz */
    public CardPaymentsDisabledException(String language) {
        super(HttpStatus.CONFLICT, CODE, Texts.INSTANCE.get(BotTexts.language(language), TEXT_KEY), null);
    }
}
