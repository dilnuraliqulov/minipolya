package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

import java.util.Map;

/**
 * 429 {@code TOO_MANY_ATTEMPTS}: too many invite look-ups or joins from this user or this
 * address in the last minute — the guard against guessing codes. {@code data.minutesRemaining}.
 */
public class InviteRateLimitedException extends CodedApiException {

    public InviteRateLimitedException(long minutesRemaining) {
        super(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS", "Too many invite attempts, try again later",
                Map.of("minutesRemaining", minutesRemaining));
    }
}
