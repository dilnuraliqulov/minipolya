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
 * Lean game summary for listings. {@code currentPlayers} is derived from
 * game_participants and populated by the service in step 10.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class GameResponse {

    private UUID id;
    private String type;
    private String status;
    private String title;
    private String stadiumName;
    /** The stadium's cover photo (lowest position), relative like every upload; only on {@code GET /api/games/my}, absent without photos. */
    private String stadiumCoverPhotoUrl;
    /** The stadium's district; absent on stadiums added before districts. */
    private String stadiumDistrict;
    /** The stadium's format ({@code 5x5} … {@code 11x11}). */
    private String stadiumFormat;
    private String creatorName;
    private Integer maxPlayers;
    private Integer currentPlayers;
    private OffsetDateTime startsAt;
    private OffsetDateTime endsAt;
    /** What the players pay for this game altogether, as on its detail. */
    private Long totalPrice;

    @JsonProperty("isPublic")
    private boolean isPublic;
}
