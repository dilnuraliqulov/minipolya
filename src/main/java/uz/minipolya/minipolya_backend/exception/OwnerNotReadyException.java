package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;
import uz.minipolya.minipolya_backend.telegram.BotTexts;

/**
 * 409 {@code OWNER_NOT_READY}: the stadium's owner cannot receive card payouts
 * ({@code OwnerLegalDetails.canReceivePayouts}: legal form, a valid tax id, a signed ATMOS
 * contract and its recipient id) — say the contract was moved back to pending after the
 * stadium was approved. Thrown before any row is written or any provider call is made, so
 * the player never sees the provider's refusal as a 502.
 *
 * <p>The message is in the user's language (uz / ru / en, key {@code error.owner_not_ready}
 * of the bot texts).
 */
public class OwnerNotReadyException extends CodedApiException {

    public static final String CODE = "OWNER_NOT_READY";
    static final String TEXT_KEY = "error.owner_not_ready";

    /** The bot texts, read once: this exception is thrown from services built by hand in tests too. */
    private static final class Texts {
        private static final BotTexts INSTANCE = new BotTexts();
    }

    /** @param language the user's saved language; anything else means uz */
    public OwnerNotReadyException(String language) {
        super(HttpStatus.CONFLICT, CODE, Texts.INSTANCE.get(BotTexts.language(language), TEXT_KEY), null);
    }
}
