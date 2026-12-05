package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

/**
 * 400: a contact from the Mini App that cannot be saved. {@code CONTACT_INVALID} (not signed
 * by Telegram for this bot, or too old), {@code CONTACT_NOT_OWN} (someone else's contact) or
 * {@code PHONE_NOT_UZBEK}. Never 401: that would sign the Mini App in again.
 */
public class ContactRejectedException extends CodedApiException {

    public ContactRejectedException(String code, String message) {
        super(HttpStatus.BAD_REQUEST, code, message, null);
    }
}
