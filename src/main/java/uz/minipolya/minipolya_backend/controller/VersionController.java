package uz.minipolya.minipolya_backend.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.minipolya.minipolya_backend.config.BuildInfo;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;
import uz.minipolya.minipolya_backend.dto.response.VersionResponse;

/**
 * {@code GET /api/version} — public (SecurityConfig). The auto-update script checks it after
 * every deploy, and the frontend shows it. See docs/claude/environments.md.
 */
@RestController
@RequiredArgsConstructor
public class VersionController {

    private final BuildInfo buildInfo;

    @GetMapping("/api/version")
    public ApiResponse<VersionResponse> version() {
        return ApiResponse.ok(VersionResponse.builder()
                .commit(buildInfo.commit())
                .built(buildInfo.built())
                .env(buildInfo.env())
                .build());
    }
}
