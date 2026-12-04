package uz.minipolya.minipolya_backend.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import uz.minipolya.minipolya_backend.telegram.TelegramClients;
import org.springframework.web.bind.annotation.RestController;
import uz.minipolya.minipolya_backend.dto.request.SharePhoneRequest;
import uz.minipolya.minipolya_backend.dto.request.UpdateUserRequest;
import uz.minipolya.minipolya_backend.dto.response.ApiResponse;
import uz.minipolya.minipolya_backend.dto.response.UserResponse;
import uz.minipolya.minipolya_backend.service.PhoneShareService;
import uz.minipolya.minipolya_backend.service.UserService;

import java.util.UUID;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final PhoneShareService phoneShareService;

    @GetMapping("/me")
    public ApiResponse<UserResponse> me(@AuthenticationPrincipal UUID userId) {
        return ApiResponse.ok(userService.getCurrentUser(userId));
    }

    @PatchMapping("/me")
    public ApiResponse<UserResponse> updateMe(@AuthenticationPrincipal UUID userId,
                                              @Valid @RequestBody UpdateUserRequest request) {
        return ApiResponse.ok(userService.updateProfile(userId, request));
    }

    /**
     * The contact the Mini App got from {@code requestContact}, signed by Telegram: saved as the
     * verified phone straight away. 409 PHONE_IN_USE (another account's), 400 CONTACT_INVALID /
     * CONTACT_NOT_OWN / PHONE_NOT_UZBEK. The bot receives the same contact and saves it too.
     */
    @PostMapping("/me/phone")
    public ApiResponse<UserResponse> sharePhone(@AuthenticationPrincipal UUID userId,
                                                @Valid @RequestBody SharePhoneRequest request,
                                                @RequestHeader(value = TelegramClients.HEADER, required = false)
                                                String client) {
        return ApiResponse.ok(phoneShareService.shareFromMiniApp(userId, request.getContact(), client),
                "Phone saved");
    }
}
