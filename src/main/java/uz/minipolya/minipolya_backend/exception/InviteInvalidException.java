package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

/**
 * 404 {@code INVITE_INVALID}: no team has this invite code — it never existed, or the leader
 * renewed the link and this one stopped working. (Codes never expire, so there is no
 * INVITE_EXPIRED.)
 */
public class InviteInvalidException extends CodedApiException {

    public InviteInvalidException() {
        super(HttpStatus.NOT_FOUND, "INVITE_INVALID", "Invite not found", null);
    }
}
