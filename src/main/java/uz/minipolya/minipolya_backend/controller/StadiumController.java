package uz.minipolya.minipolya_backend.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uz.minipolya.minipolya_backend.dto.request.CreateStadiumRequest;
import uz.minipolya.minipolya_backend.dto.request.UpdateStadiumRequest;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;
import uz.minipolya.minipolya_backend.dto.response.AvailabilityResponse;
import uz.minipolya.minipolya_backend.dto.response.PageResponse;
import uz.minipolya.minipolya_backend.dto.response.StadiumDetailResponse;
import uz.minipolya.minipolya_backend.dto.response.StadiumResponse;
import uz.minipolya.minipolya_backend.service.PhoneGate;
import uz.minipolya.minipolya_backend.service.AvailabilityService;
import uz.minipolya.minipolya_backend.service.StadiumService;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class StadiumController {

    private final StadiumService stadiumService;
    private final AvailabilityService availabilityService;
    private final PhoneGate phoneGate;

    // ---- Public (players) ----

    /** Public; a signed-in caller also gets {@code isFavorited} on each stadium. */
    @GetMapping("/api/stadiums")
    public ApiResponse<PageResponse<StadiumResponse>> list(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String format,
            @RequestParam(required = false) Long maxPrice,
            @RequestParam(required = false) String district,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(stadiumService.searchPublic(q, format, maxPrice, district, date, userId, page, size));
    }

    @GetMapping("/api/stadiums/{id}")
    public ApiResponse<StadiumDetailResponse> detail(@AuthenticationPrincipal UUID userId,
                                                     @PathVariable UUID id) {
        return ApiResponse.ok(stadiumService.getPublicDetail(id, userId));
    }

    @GetMapping("/api/stadiums/{stadiumId}/availability")
    public ApiResponse<AvailabilityResponse> availability(
            @PathVariable UUID stadiumId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ApiResponse.ok(availabilityService.getAvailability(stadiumId, date));
    }

    // ---- Owner ----

    @PostMapping("/api/owner/stadiums")
    public ApiResponse<StadiumDetailResponse> create(@AuthenticationPrincipal UUID ownerId,
                                                     @Valid @RequestBody CreateStadiumRequest request) {
        phoneGate.require(ownerId);   // owner registration: the first stadium makes them an owner
        return ApiResponse.ok(stadiumService.create(ownerId, request), "Stadium submitted for review");
    }

    /** R35: the owner's own stadium, any status, exactly as {@code PUT} answers it. */
    @GetMapping("/api/owner/stadiums/{id}")
    public ApiResponse<StadiumDetailResponse> ownerDetail(@AuthenticationPrincipal UUID ownerId,
                                                          @PathVariable UUID id) {
        return ApiResponse.ok(stadiumService.getOwnerDetail(ownerId, id));
    }

    @PutMapping("/api/owner/stadiums/{id}")
    public ApiResponse<StadiumDetailResponse> update(@AuthenticationPrincipal UUID ownerId,
                                                     @PathVariable UUID id,
                                                     @Valid @RequestBody UpdateStadiumRequest request) {
        return ApiResponse.ok(stadiumService.update(ownerId, id, request));
    }

    @GetMapping("/api/owner/stadiums")
    public ApiResponse<List<StadiumResponse>> myStadiums(@AuthenticationPrincipal UUID ownerId) {
        return ApiResponse.ok(stadiumService.listOwnerStadiums(ownerId));
    }
}
