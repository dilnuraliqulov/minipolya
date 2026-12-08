package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.dto.response.UserResponse;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.exception.CodedApiException;
import uz.minipolya.minipolya_backend.exception.PhoneTakenException;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.util.TelegramAuthValidator;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The contact the Mini App gets from requestContact, signed by Telegram like initData: only a
 * valid, fresh, own, Uzbek contact is saved; another account's number is PHONE_IN_USE.
 */
@ExtendWith(OutputCaptureExtension.class)
class PhoneShareServiceTest {

    private static final String TOKEN = "123456:TEST-BOT-TOKEN";
    private static final long TG = 5_550_001L;
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    private final ObjectMapper json = JsonMapper.builder().build();
    private final UserRepository users = mock(UserRepository.class);
    private final UserService userService = mock(UserService.class);
    private final UUID userId = UUID.randomUUID();
    private PhoneShareService service;

    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties();
        properties.getBot().setToken(TOKEN);
        service = new PhoneShareService(new TelegramAuthValidator(properties, json, Clock.fixed(NOW, ZoneOffset.UTC)),
                users, userService, json,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(users.findById(userId)).thenReturn(Optional.of(User.builder().id(userId).telegramId(TG).name("Ali").build()));
        when(userService.getCurrentUser(userId)).thenReturn(UserResponse.builder().phoneVerified(true).build());
        when(userService.saveVerifiedPhone(any(), anyString(), any())).thenReturn(true);
    }

    @Test
    void theOwnSignedContactIsSavedNormalised() {
        UserResponse me = service.shareFromMiniApp(userId, signed(TG, "998911234543", NOW, TOKEN), "ios 8.0");

        verify(userService).saveVerifiedPhone(userId, "+998911234543", UserService.PhoneSource.MINI_APP);
        assertThat(me.isPhoneVerified()).isTrue();
    }

    @Test
    void someoneElsesContactIsRefused() {
        assertCode(() -> service.shareFromMiniApp(userId, signed(TG + 1, "998911234543", NOW, TOKEN), "ios 8.0"),
                "CONTACT_NOT_OWN");
        verify(userService, never()).saveVerifiedPhone(any(), anyString(), any());
    }

    @Test
    void aContactNotSignedWithThisBotsTokenIsRefused() {
        assertCode(() -> service.shareFromMiniApp(userId, signed(TG, "998911234543", NOW, "999:OTHER"), "ios 8.0"),
                "CONTACT_INVALID");
        String tampered = signed(TG, "998911234543", NOW, TOKEN).replace("4543", "4544");
        assertCode(() -> service.shareFromMiniApp(userId, tampered, "ios 8.0"), "CONTACT_INVALID");
        verify(userService, never()).saveVerifiedPhone(any(), anyString(), any());
    }

    @Test
    void aContactSignedMoreThanFiveMinutesAgoIsRefused() {
        assertThat(PhoneShareService.MAX_AGE).isEqualTo(java.time.Duration.ofMinutes(5));
        assertCode(() -> service.shareFromMiniApp(userId,
                signed(TG, "998911234543", NOW.minusSeconds(5 * 60 + 1), TOKEN), "ios 8.0"),
                "CONTACT_INVALID");
        service.shareFromMiniApp(userId, signed(TG, "998911234543", NOW.minusSeconds(4 * 60), TOKEN), "ios 8.0");
        verify(userService).saveVerifiedPhone(userId, "+998911234543", UserService.PhoneSource.MINI_APP);
    }

    @Test
    void aNonUzbekNumberIsRefused() {
        assertCode(() -> service.shareFromMiniApp(userId, signed(TG, "79123456789", NOW, TOKEN), "ios 8.0"), "PHONE_NOT_UZBEK");
    }

    @Test
    void anotherAccountsNumberIsPhoneInUseAndLoggedMasked(CapturedOutput output) {
        when(userService.saveVerifiedPhone(eq(userId), eq("+998911234543"), any())).thenThrow(new PhoneTakenException());

        assertCode(() -> service.shareFromMiniApp(userId, signed(TG, "+998911234543", NOW, TOKEN), "ios 8.0"), "PHONE_IN_USE");
        assertThat(output.getAll()).contains("+998 91 *** ** 43").doesNotContain("998911234543");
    }

    @Test
    void theConfirmationIsLoggedWithItsPathAndClientButNeverTheNumber(CapturedOutput output) {
        service.shareFromMiniApp(userId, signed(TG, "998911234543", NOW, TOKEN), "tdesktop 7.10");

        assertThat(output.getAll())
                .contains("phone confirmed via signed callback (client tdesktop 7.10)")
                .doesNotContain("998911234543").doesNotContain("*** ** 43");
    }

    @Test
    void aMissingOrOddClientHeaderIsLoggedAsUnknown(CapturedOutput output) {
        service.shareFromMiniApp(userId, signed(TG, "998911234543", NOW, TOKEN), "ios\n8.0 FAKE LOG LINE");

        assertThat(output.getAll()).contains("phone confirmed via signed callback (client unknown)")
                .doesNotContain("FAKE LOG LINE");
    }

    private static void assertCode(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOf(CodedApiException.class)
                .satisfies(ex -> assertThat(((CodedApiException) ex).getCode()).isEqualTo(code));
    }

    /** What Telegram hands the Mini App after requestContact: contact JSON, auth_date and hash. */
    private String signed(long contactUserId, String phone, Instant at, String botToken) {
        Map<String, String> fields = new TreeMap<>();
        fields.put("contact", json.writeValueAsString(Map.of(
                "user_id", contactUserId, "phone_number", phone, "first_name", "Ali")));
        fields.put("auth_date", Long.toString(at.getEpochSecond()));
        String checkString = fields.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("\n"));
        String hash = HexFormat.of().formatHex(hmac(hmac("WebAppData".getBytes(StandardCharsets.UTF_8),
                botToken.getBytes(StandardCharsets.UTF_8)), checkString.getBytes(StandardCharsets.UTF_8)));
        fields.put("hash", hash);
        return fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
