package uz.minipolya.minipolya_backend.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * {@code POST /api/users/me/phone}: the raw, Telegram-signed string the Mini App receives
 * after {@code WebApp.requestContact} ({@code contact=…&auth_date=…&hash=…}), passed on as-is.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SharePhoneRequest {

    @NotBlank(message = "contact is required")
    @Size(max = 4096, message = "contact is too long")
    private String contact;

    /** The phone is personal data: never printed by a log line that prints the request. */
    @Override
    public String toString() {
        return "SharePhoneRequest(contact=***)";
    }
}
