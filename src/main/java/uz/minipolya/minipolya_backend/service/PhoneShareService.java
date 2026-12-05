package uz.minipolya.minipolya_backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import uz.minipolya.minipolya_backend.dto.response.UserResponse;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.ContactRejectedException;
import uz.minipolya.minipolya_backend.exception.PhoneTakenException;
import uz.minipolya.minipolya_backend.exception.ResourceNotFoundException;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.telegram.TelegramClients;
import uz.minipolya.minipolya_backend.util.PhoneMask;
import uz.minipolya.minipolya_backend.util.TelegramAuthValidator;
import uz.minipolya.minipolya_backend.util.UzbekPhone;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The contact the Mini App receives after {@code WebApp.requestContact}: a query string signed
 * by Telegram exactly like initData ({@code contact=<json>&auth_date=…&hash=…}). Verified with
 * the bot token, then held to the same rules as a contact sent to the bot — the signed-in
 * user's own, Uzbek, not another account's — and saved as their verified phone.
 *
 * <p>The same contact also reaches the bot as a message; whichever arrives first saves it and
 * the other changes nothing. A client whose Telegram gives no signed answer simply waits for
 * the bot, polling {@code GET /api/users/me}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PhoneShareService {

    /** A signed contact older than this is refused (a replay of an old share). */
    static final Duration MAX_AGE = Duration.ofMinutes(5);

    private final TelegramAuthValidator validator;
    private final UserRepository userRepository;
    private final UserService userService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * @param client the Mini App's {@code X-Telegram-Client} header ("ios 8.0"), only for the
     *               log line; absent or malformed is logged as "unknown"
     */
    public UserResponse shareFromMiniApp(UUID userId, String signedContact, String client) {
        Map<String, String> fields = validator.verifiedFields(signedContact);
        if (fields == null) {
            log.warn("[phone] user={} sent a contact Telegram did not sign", userId);
            throw invalid("Contact is not signed by Telegram");
        }
        Instant signedAt = authDate(fields.get("auth_date"));
        if (signedAt == null || signedAt.isBefore(clock.instant().minus(MAX_AGE))) {
            throw invalid("Contact is too old");
        }
        JsonNode contact = contact(fields.get("contact"));

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        JsonNode contactUserId = contact.path("user_id");
        if (user.getTelegramId() == null || !contactUserId.canConvertToLong()
                || contactUserId.asLong() != user.getTelegramId()) {
            log.info("[phone] user={} sent someone else's contact: refused", userId);
            throw new ContactRejectedException("CONTACT_NOT_OWN", "Only your own contact can be shared");
        }
        String phone = UzbekPhone.normalise(contact.path("phone_number").asString("")).orElse(null);
        if (phone == null) {
            log.info("[phone] user={} shared a non-Uzbek number", userId);
            throw new ContactRejectedException("PHONE_NOT_UZBEK", "Only Uzbek phone numbers are accepted");
        }
        try {
            if (userService.saveVerifiedPhone(userId, phone, UserService.PhoneSource.MINI_APP)) {
                log.info("[phone] user={} phone confirmed via signed callback (client {})",
                        userId, TelegramClients.describe(client));
            }
        } catch (PhoneTakenException ex) {
            log.warn("[phone] user={} shared {}, which another account already has: not saved",
                    userId, PhoneMask.mask(phone));
            throw ex;
        }
        return userService.getCurrentUser(userId);
    }

    private static Instant authDate(String value) {
        try {
            return value == null ? null : Instant.ofEpochSecond(Long.parseLong(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private JsonNode contact(String json) {
        if (json == null || json.isBlank()) {
            throw invalid("Contact is missing");
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node == null || !node.isObject()) {
                throw invalid("Contact is malformed");
            }
            return node;
        } catch (JacksonException ex) {
            throw invalid("Contact is malformed");
        }
    }

    private static ContactRejectedException invalid(String message) {
        return new ContactRejectedException("CONTACT_INVALID", message);
    }
}
