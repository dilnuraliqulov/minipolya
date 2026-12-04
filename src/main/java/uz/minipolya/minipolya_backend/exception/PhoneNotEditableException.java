package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

/**
 * 400 {@code PHONE_NOT_EDITABLE}: a typed phone cannot be verified, so the profile update no
 * longer changes it. The phone comes only from the user's own Telegram contact.
 */
public class PhoneNotEditableException extends CodedApiException {

    public PhoneNotEditableException() {
        super(HttpStatus.BAD_REQUEST, "PHONE_NOT_EDITABLE",
                "The phone can only be shared through Telegram", null);
    }
}
