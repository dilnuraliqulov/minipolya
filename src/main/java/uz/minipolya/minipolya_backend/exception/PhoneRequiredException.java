package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

/**
 * 409: the action needs a phone Telegram has confirmed (booking, team games, owner
 * registration) and the user has none. Thrown before any row is written or any provider
 * called; the Mini App asks for the contact and repeats the request.
 */
public class PhoneRequiredException extends CodedApiException {

    public PhoneRequiredException() {
        super(HttpStatus.CONFLICT, "PHONE_REQUIRED", "A verified phone number is required", null);
    }
}
