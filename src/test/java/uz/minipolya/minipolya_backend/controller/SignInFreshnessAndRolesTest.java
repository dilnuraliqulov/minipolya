package uz.minipolya.minipolya_backend.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * H5: Telegram initData is only good for a day — a leaked copy cannot be swapped for a fresh
 * JWT forever. M4: admin and owner rights are read from the user as stored now, so a token
 * issued before the role was taken away no longer carries it.
 */
@DatabaseTest
class SignInFreshnessAndRolesTest {

    /** The bot token {@code @DatabaseTest} configures; initData is signed with it. */
    private static final String BOT_TOKEN = "test-bot-token";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private TestData data;
    @Autowired
    private UserRepository users;

    // ---- H5 ----

    @Test
    void freshInitDataSignsIn() throws Exception {
        signIn(initData(990_000_001L, Instant.now().minusSeconds(30)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty());
    }

    @Test
    void initDataOlderThanADayIsRefusedWith401() throws Exception {
        signIn(initData(990_000_002L, Instant.now().minus(Duration.ofHours(24)).minusSeconds(60)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void initDataDatedInTheFutureIsRefusedWith401() throws Exception {
        signIn(initData(990_000_003L, Instant.now().plus(Duration.ofMinutes(10))))
                .andExpect(status().isUnauthorized());
    }

    // ---- M4 ----

    @Test
    void anAdminDemotedAfterSigningInIsRefusedOnAdminEndpoints() throws Exception {
        User admin = data.admin("Soon Former Admin");
        String oldToken = data.bearer(admin); // carries isAdmin=true
        mvc.perform(get("/api/admin/payments").header("Authorization", oldToken))
                .andExpect(status().isOk());

        admin.setAdmin(false);
        users.saveAndFlush(admin);

        mvc.perform(get("/api/admin/payments").header("Authorization", oldToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void anOwnerWhoseRoleWasTakenAwayIsRefusedOnOwnerEndpoints() throws Exception {
        User owner = data.owner("Soon Former Owner");
        String oldToken = data.bearer(owner); // carries isOwner=true
        mvc.perform(get("/api/owner/dashboard/stadiums").header("Authorization", oldToken))
                .andExpect(status().isOk());

        owner.setOwner(false);
        users.saveAndFlush(owner);

        mvc.perform(get("/api/owner/dashboard/stadiums").header("Authorization", oldToken))
                .andExpect(status().isForbidden());
    }

    // ---- helpers ----

    private org.springframework.test.web.servlet.ResultActions signIn(String initData) throws Exception {
        return mvc.perform(post("/api/auth/telegram")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"initData\":\"" + initData.replace("\"", "\\\"") + "\"}"));
    }

    /** initData exactly as Telegram signs it (WebAppData HMAC over the sorted fields). */
    private static String initData(long telegramId, Instant authDate) throws Exception {
        String user = "{\"id\":" + telegramId + ",\"first_name\":\"Fresh\",\"language_code\":\"uz\"}";
        String date = Long.toString(authDate.getEpochSecond());
        String dataCheckString = "auth_date=" + date + "\nuser=" + user;
        byte[] secret = hmac("WebAppData".getBytes(StandardCharsets.UTF_8), BOT_TOKEN.getBytes(StandardCharsets.UTF_8));
        String hash = HexFormat.of().formatHex(hmac(secret, dataCheckString.getBytes(StandardCharsets.UTF_8)));
        return "user=" + URLEncoder.encode(user, StandardCharsets.UTF_8) + "&auth_date=" + date + "&hash=" + hash;
    }

    private static byte[] hmac(byte[] key, byte[] message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(message);
    }
}
