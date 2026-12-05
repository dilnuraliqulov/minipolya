package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;

/** 409 {@code ALREADY_MEMBER}: joining a team the user is already in. */
public class AlreadyMemberException extends CodedApiException {

    public AlreadyMemberException() {
        super(HttpStatus.CONFLICT, "ALREADY_MEMBER", "User is already a member of this team", null);
    }
}
