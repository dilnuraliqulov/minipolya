package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

/**
 * 409 {@code PHONE_IN_USE}: the phone a user shared belongs to another account (users.phone
 * is unique). Accounts are never merged and the other account's phone is never overwritten.
 */
public class PhoneTakenException extends CodedApiException {

    public PhoneTakenException() {
        super(HttpStatus.CONFLICT, "PHONE_IN_USE", "Phone is already used by another account", null);
    }
}
