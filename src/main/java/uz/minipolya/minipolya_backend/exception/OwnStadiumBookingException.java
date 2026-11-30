package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

/**
 * An owner tried to take their own pitch through the player flow: HTTP 403 with the code
 * {@code OWN_STADIUM}, so the Mini App can tell it from any other 403 and say what to do
 * instead (a manual booking in owner mode). Thrown before a booking row exists or the
 * provider is called.
 */
public class OwnStadiumBookingException extends CodedApiException {

    public static final String CODE = "OWN_STADIUM";
    public static final String MESSAGE =
            "Bu sizning maydoningiz. Uni band qilish uchun ega rejimida qoʻlda bron qoʻshing";

    public OwnStadiumBookingException() {
        super(HttpStatus.FORBIDDEN, CODE, MESSAGE, null);
    }
}
