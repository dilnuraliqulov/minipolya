package uz.minipolya.minipolya_backend.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * What a team's leader may change after the team exists: its level ({@code havaskor},
 * {@code orta}, {@code professional}) and whether members may share the invite link. At least
 * one of the two; the name is not editable.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateTeamRequest {

    /** havaskor / orta / professional; absent = unchanged. */
    private String level;

    /** Members may see and share the invite link; absent = unchanged. */
    private Boolean membersCanInvite;
}
