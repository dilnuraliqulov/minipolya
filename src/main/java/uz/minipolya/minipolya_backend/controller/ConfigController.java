package uz.minipolya.minipolya_backend.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;
import uz.minipolya.minipolya_backend.dto.response.PublicConfigResponse;
import uz.minipolya.minipolya_backend.service.PlatformSettingsService;

/**
 * {@code GET /api/config} — public (SecurityConfig): the switches the Mini App reads to
 * decide what to offer. Today only {@code cardPaymentsEnabled}, the card-payment kill switch
 * an admin turns at {@code PUT /api/admin/settings/card-payments}.
 */
@RestController
@RequiredArgsConstructor
public class ConfigController {

    private final PlatformSettingsService platformSettingsService;

    @GetMapping("/api/config")
    public ApiResponse<PublicConfigResponse> config() {
        return ApiResponse.ok(PublicConfigResponse.builder()
                .cardPaymentsEnabled(platformSettingsService.cardPaymentsEnabled())
                .build());
    }
}
