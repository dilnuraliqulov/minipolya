package uz.minipolya.minipolya_backend.dto.request;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Partial profile update for {@code PATCH /api/users/me}. Every field is optional;
 * only non-null values are applied. {@code firstName}, {@code lastName} and
 * {@code phone} are checked by {@code UserService} (trimmed, with exact messages).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateUserRequest {

    @Size(min = 1, max = 120, message = "name must be between 1 and 120 characters")
    private String name;

    @Pattern(regexp = "uz|ru|en", message = "language must be one of: uz, ru, en")
    private String language;

    /** Trimmed, 1-60 characters. Setting it (or lastName) rewrites name as "first last". */
    private String firstName;

    /** Optional: trimmed, up to 60 characters; an empty string clears it. */
    private String lastName;

    /**
     * Accepted only when it equals the phone already saved (no change); any other value is 400
     * PHONE_NOT_EDITABLE — the phone comes only from the user's own Telegram contact.
     */
    private String phone;

    /**
     * One of the Mini App's profile pictures ({@code ProfileAvatars}, e.g. "ball"); an empty
     * string clears it, back to the Telegram photo. Any other value is 400.
     */
    private String avatar;
}
