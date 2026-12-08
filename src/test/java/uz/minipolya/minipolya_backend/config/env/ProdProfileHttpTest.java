package uz.minipolya.minipolya_backend.config.env;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.Audited;
import uz.minipolya.minipolya_backend.service.AuditService;
import uz.minipolya.minipolya_backend.service.LoginRateLimiter;
import uz.minipolya.minipolya_backend.support.TestDatabaseCondition;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;

/**
 * The application started under {@code prod,atmos} — application-prod.yaml and every prod
 * guard — on a real port, because forwarded headers are Tomcat's RemoteIpValve and MockMvc
 * never runs it.
 *
 * <p>The request comes from loopback, one of the valve's internal proxies, exactly as Caddy's
 * does from the compose network. The audit service is a mock: audit entries can never be
 * deleted, and this test commits (no test transaction around real HTTP). Its own small pool,
 * so the suite stays inside PostgreSQL's connection limit.
 */
@ExtendWith(TestDatabaseCondition.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        // Per-server values a prod server takes from .env, here throwaway ones. The database is
        // the test database; DB_USERNAME / DB_PASSWORD come from the environment or .env, as
        // for every database test.
        "DB_URL=${TEST_DB_URL:" + TestDatabaseCondition.DEFAULT_URL + "}",
        "JWT_SECRET=prod-profile-test-secret-prod-profile-test-secret",
        "BOT_TOKEN=test-bot-token",
        "CARD_TOKEN_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "UPLOADS_DIR=target/test-uploads",
        "ATMOS_BASE_URL=https://atmos.invalid",
        "ATMOS_ENVIRONMENT=production",
        "ATMOS_CONSUMER_KEY=test-key",
        "ATMOS_CONSUMER_SECRET=test-secret",
        "ATMOS_STORE_ID=1",
        "ATMOS_PLATFORM_RECIPIENT_ID=2",
        "TELEGRAM_WEBHOOK_SECRET=prod-profile-test-webhook-secret-0123456789",
        // Never call Telegram or run the jobs from a test.
        "app.bot.enabled=false",
        "app.bot.setup-on-startup=false",
        "app.scheduling.enabled=false",
        // Two connections are plenty for a handful of requests.
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=1"
})
@ActiveProfiles({"prod", "atmos"})
class ProdProfileHttpTest {

    private static final String CLIENT_IP = "203.0.113.9";

    @LocalServerPort
    private int port;

    @MockitoBean
    private AuditService auditService;

    @MockitoSpyBean
    private LoginRateLimiter loginRateLimiter;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void forgetEarlierCalls() {
        clearInvocations(auditService, loginRateLimiter);
    }

    @Test
    void theClientIpFromXForwardedForReachesTheSignInLimiterAndTheAuditLog() throws Exception {
        HttpResponse<String> response = adminLogin("{\"username\":\"nobody-" + UUID.randomUUID()
                + "\",\"password\":\"not-the-password\"}", CLIENT_IP);

        assertThat(response.statusCode()).isEqualTo(401);
        verify(loginRateLimiter).acquire(CLIENT_IP);
        assertThat(Audited.one(auditService, AuditAction.ADMIN_LOGIN_FAILED).getIp()).isEqualTo(CLIENT_IP);
    }

    @Test
    void withoutTheHeaderItIsThePeersAddress() throws Exception {
        adminLogin("{\"username\":\"nobody-" + UUID.randomUUID() + "\",\"password\":\"x\"}", null);

        String ip = Audited.one(auditService, AuditAction.ADMIN_LOGIN_FAILED).getIp();
        assertThat(ip).isIn("127.0.0.1", "0:0:0:0:0:0:0:1");
    }

    @Test
    void aMalformedBodyIsAnsweredWithoutTheParsersText() throws Exception {
        HttpResponse<String> response = adminLogin("{not json", null);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("Malformed request body");
        assertNoInternals(response.body());
    }

    @Test
    void aRequestTheFirewallRejectsGetsSpringsErrorPageWithNoDetail() throws Exception {
        // StrictHttpFirewall refuses a ';' in the path; that never reaches
        // GlobalExceptionHandler, so this is the response server.error.* shapes.
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/stadiums;x=1")).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isGreaterThanOrEqualTo(400);
        assertNoInternals(response.body());
        assertThat(response.body()).doesNotContain("malicious", "RequestRejected");
    }

    private HttpResponse<String> adminLogin(String body, String forwardedFor) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/auth/admin/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertNoInternals(String body) {
        assertThat(body).doesNotContain("Exception", "exception", "trace", "at org.", "at uz.",
                "JSON parse error", "Unexpected character");
    }
}
