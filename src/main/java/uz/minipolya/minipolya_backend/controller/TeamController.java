package uz.minipolya.minipolya_backend.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import uz.minipolya.minipolya_backend.dto.request.AddTeamMemberRequest;
import uz.minipolya.minipolya_backend.dto.request.CreateTeamRequest;
import uz.minipolya.minipolya_backend.dto.request.JoinTeamRequest;
import uz.minipolya.minipolya_backend.dto.request.UpdateTeamRequest;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;
import uz.minipolya.minipolya_backend.dto.response.TeamDetailResponse;
import uz.minipolya.minipolya_backend.dto.response.TeamInvitePreviewResponse;
import uz.minipolya.minipolya_backend.dto.response.TeamInviteResponse;
import uz.minipolya.minipolya_backend.dto.response.TeamResponse;
import jakarta.servlet.http.HttpServletRequest;
import uz.minipolya.minipolya_backend.service.InviteRateLimiter;
import uz.minipolya.minipolya_backend.service.TeamService;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class TeamController {

    private final TeamService teamService;
    private final InviteRateLimiter inviteRateLimiter;

    @PostMapping("/api/teams")
    public ApiResponse<TeamDetailResponse> create(@AuthenticationPrincipal UUID userId,
                                                  @Valid @RequestBody CreateTeamRequest request) {
        return ApiResponse.ok(teamService.create(userId, request), "Team created");
    }

    /** The team's level — the leader only. The name is not editable. */
    @PatchMapping("/api/teams/{id}")
    public ApiResponse<TeamDetailResponse> update(@AuthenticationPrincipal UUID userId,
                                                  @PathVariable UUID id,
                                                  @Valid @RequestBody UpdateTeamRequest request) {
        return ApiResponse.ok(teamService.update(userId, id, request), "Team updated");
    }

    @GetMapping("/api/teams/me")
    public ApiResponse<List<TeamResponse>> listMine(@AuthenticationPrincipal UUID userId) {
        return ApiResponse.ok(teamService.listMine(userId));
    }

    /** R32: the team's invite code (created on first request). The leader, or members if allowed. */
    @GetMapping("/api/teams/{id}/invite")
    public ApiResponse<TeamInviteResponse> invite(@AuthenticationPrincipal UUID userId, @PathVariable UUID id) {
        return ApiResponse.ok(teamService.getInvite(userId, id));
    }

    /** R32: a new invite code; old links stop working at once. Leader only. Both paths. */
    @PostMapping({"/api/teams/{id}/invite", "/api/teams/{id}/invite/regenerate"})
    public ApiResponse<TeamInviteResponse> renewInvite(@AuthenticationPrincipal UUID userId, @PathVariable UUID id) {
        return ApiResponse.ok(teamService.renewInvite(userId, id), "Invite link renewed");
    }

    /** R32: the team an invite code leads to, and whether the caller is already in it. */
    @GetMapping("/api/teams/invite/{code}")
    public ApiResponse<TeamInvitePreviewResponse> previewInvite(@AuthenticationPrincipal UUID userId,
                                                                @PathVariable String code,
                                                                HttpServletRequest http) {
        inviteRateLimiter.acquire("user:" + userId, "ip:" + http.getRemoteAddr());
        return ApiResponse.ok(teamService.previewInvite(userId, code));
    }

    /** R32: join a team from its invite code. No phone needed. */
    @PostMapping("/api/teams/invite/{code}/join")
    public ApiResponse<TeamDetailResponse> joinByPath(@AuthenticationPrincipal UUID userId,
                                                      @PathVariable String code,
                                                      HttpServletRequest http) {
        inviteRateLimiter.acquire("user:" + userId, "ip:" + http.getRemoteAddr());
        return ApiResponse.ok(teamService.joinByInvite(userId, code), "Joined team");
    }

    /** R32: the same join with the code in the body (kept for older clients). */
    @PostMapping("/api/teams/join")
    public ApiResponse<TeamDetailResponse> join(@AuthenticationPrincipal UUID userId,
                                                @Valid @RequestBody JoinTeamRequest request,
                                                HttpServletRequest http) {
        inviteRateLimiter.acquire("user:" + userId, "ip:" + http.getRemoteAddr());
        return ApiResponse.ok(teamService.joinByInvite(userId, request.getCode()), "Joined team");
    }

    @GetMapping("/api/teams/{id}")
    public ApiResponse<TeamDetailResponse> getDetail(@PathVariable UUID id) {
        return ApiResponse.ok(teamService.getDetail(id));
    }

    @PostMapping("/api/teams/{id}/members")
    public ApiResponse<TeamDetailResponse> addMember(@AuthenticationPrincipal UUID userId,
                                                     @PathVariable UUID id,
                                                     @Valid @RequestBody AddTeamMemberRequest request) {
        return ApiResponse.ok(teamService.addMember(userId, id, request), "Member added");
    }

    @DeleteMapping("/api/teams/{id}/members/{userId}")
    public ApiResponse<Void> removeMember(@AuthenticationPrincipal UUID requesterId,
                                          @PathVariable UUID id,
                                          @PathVariable UUID userId) {
        teamService.removeMember(requesterId, id, userId);
        return ApiResponse.ok(null, "Member removed");
    }

    @DeleteMapping("/api/teams/{id}")
    public ApiResponse<Void> delete(@AuthenticationPrincipal UUID userId,
                                    @PathVariable UUID id) {
        teamService.delete(userId, id);
        return ApiResponse.ok(null, "Team deleted");
    }
}
