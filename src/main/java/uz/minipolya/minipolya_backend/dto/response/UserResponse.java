package uz.minipolya.minipolya_backend.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Public-facing user projection. Never expose the {@link uz.minipolya.minipolya_backend.entity.User}
 * entity directly.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class UserResponse {

    private UUID id;
    private String phone;
    /** The phone for display, e.g. "+998 90 *** ** 58"; absent when there is none. */
    private String maskedPhone;
    /**
     * True when Telegram confirmed the phone as the user's own. Booking, team games and owner
     * registration need it (409 PHONE_REQUIRED otherwise). Always present.
     */
    private boolean phoneVerified;
    private String name;
    /** Only ever set by the user (PATCH /api/users/me), never from Telegram; absent until then. */
    private String firstName;
    /** Same rule as firstName. */
    private String lastName;
    private Long telegramId;
    /** Admins who sign in with a password only; absent for everyone else. */
    private String username;
    private String language;
    /** The Telegram profile photo (an https://t.me/ link); absent until Telegram sends one. */
    private String photoUrl;
    /** The picture picked from the Mini App's set (e.g. "ball"); absent when none was picked. */
    private String avatar;

    @JsonProperty("isOwner")
    private boolean isOwner;

    @JsonProperty("isAdmin")
    private boolean isAdmin;

    private OffsetDateTime createdAt;
}
