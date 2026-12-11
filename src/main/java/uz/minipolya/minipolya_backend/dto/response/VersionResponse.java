package uz.minipolya.minipolya_backend.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * {@code GET /api/version}: which build is answering. Public; three strings, nothing secret.
 * See {@link uz.minipolya.minipolya_backend.config.BuildInfo}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VersionResponse {

    /** The full git SHA the image was built from, or {@code unknown}. */
    private String commit;

    /** When the image was built, ISO-8601 UTC, or {@code unknown}. */
    private String built;

    /** {@code staging}, {@code prod}, {@code dev} or {@code local}. */
    private String env;
}
