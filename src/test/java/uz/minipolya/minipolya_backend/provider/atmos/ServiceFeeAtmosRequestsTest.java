package uz.minipolya.minipolya_backend.provider.atmos;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.provider.ChargeRequest;
import uz.minipolya.minipolya_backend.provider.HoldOutcome;
import uz.minipolya.minipolya_backend.provider.HoldRequest;
import uz.minipolya.minipolya_backend.provider.Split;
import uz.minipolya.minipolya_backend.util.CardFeeSplit;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The exact ATMOS request bodies of the service-fee model, with the brief's numbers
 * (P = 200 000, M = 50 000, S = 5 000, F = 25 000 so'm), against a mocked ATMOS:
 *
 * <ul>
 *   <li>a booking's first payment: two splits → {@code bulk/pay/create} (owner + platform);</li>
 *   <li>its remainder: one split, all the owner's → {@code pay/create};</li>
 *   <li>a team's hold: {@code hold/multiple/create} with the owner item and the platform item;</li>
 *   <li>the capture: {@code POST /hold/{id}} with the receipt's two lines;</li>
 *   <li>the staging fallback and the production guard.</li>
 * </ul>
 */
class ServiceFeeAtmosRequestsTest {

    private static final String BASE = "https://apigw.test";
    private static final String TOKEN_URL = BASE + "/token?grant_type=client_credentials";
    private static final String TOKEN_ANSWER = """
            {"access_token":"tok-abc","token_type":"Bearer","expires_in":3600}
            """;
    private static final String OK = "\"result\":{\"code\":\"OK\",\"description\":\"Нет ошибок\"}";
    private static final String RENTAL = "10305001001000000";
    private static final String SERVICE = "10399001001000000";
    private static final int BPS = 150;
    private static final String ACCOUNT = "0190c3a1-0000-7000-8000-000000000001";

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);
    private AppProperties properties;
    private MockRestServiceServer server;
    private AtmosPaymentProvider provider;

    @BeforeEach
    void setUp() {
        properties = new AppProperties();
        AppProperties.Atmos atmos = properties.getAtmos();
        atmos.setBaseUrl(BASE);
        atmos.setConsumerKey("key");
        atmos.setConsumerSecret("secret");
        atmos.setStoreId("777");
        atmos.setPlatformRecipientId("900");
        atmos.setOfdCodeRental(RENTAL);
        atmos.setOfdCodeService(SERVICE);
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        provider = on(builder);
    }

    private AtmosPaymentProvider on(RestClient.Builder builder, String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return new AtmosPaymentProvider(properties, builder, clock, environment);
    }

    private static void expectToken(MockRestServiceServer target) {
        target.expect(once(), requestTo(TOKEN_URL))
                .andRespond(withSuccess(TOKEN_ANSWER, MediaType.APPLICATION_JSON));
    }

    /** The splits PaymentService sends for a CardFeeSplit: the owner's first, then the platform's. */
    private static List<Split> splits(CardFeeSplit split) {
        return split.platformAmount() > 0
                ? List.of(Split.owner("501", split.ownerAmount()), Split.platform(split.platformAmount()))
                : List.of(Split.owner("501", split.ownerAmount()));
    }

    @Test
    void aFullBookingIsABulkPaymentOfTheOwnersPriceAndTheServiceFee() {
        CardFeeSplit full = CardFeeSplit.withPlatformFee(20_500_000L, 500_000L, BPS);
        expectToken(server);
        server.expect(requestTo(BASE + "/merchant/bulk/pay/create"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.store_id").value(777))
                .andExpect(jsonPath("$.params.length()").value(2))
                .andExpect(jsonPath("$.params[0].store_id").value(501))          // the owner's recipient
                .andExpect(jsonPath("$.params[0].amount").value(20_000_000))
                .andExpect(jsonPath("$.params[0].account").value(ACCOUNT))
                .andExpect(jsonPath("$.params[0].details").value("Pitch rental"))
                .andExpect(jsonPath("$.params[0].ofd_items.length()").value(1))
                .andExpect(jsonPath("$.params[0].ofd_items[0].ofd_code").value(RENTAL))
                .andExpect(jsonPath("$.params[0].ofd_items[0].amount").value(20_000_000))
                .andExpect(jsonPath("$.params[1].store_id").value(900))          // ATMOS_PLATFORM_RECIPIENT_ID
                .andExpect(jsonPath("$.params[1].amount").value(500_000))
                .andExpect(jsonPath("$.params[1].details").value("MiniPolya service"))
                .andExpect(jsonPath("$.params[1].ofd_items[0].ofd_code").value(SERVICE))
                .andExpect(jsonPath("$.params[1].ofd_items[0].amount").value(500_000))
                .andRespond(withSuccess("{" + OK + ",\"transaction_id\":[1001,1002]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/merchant/bulk/pay/pre-apply"))
                .andExpect(jsonPath("$.transaction_id.length()").value(2))
                .andRespond(withSuccess("{" + OK + "}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/merchant/bulk/pay/apply"))
                .andExpect(jsonPath("$.otp").value("111111"))
                .andExpect(jsonPath("$.transaction_id.length()").value(2))
                .andRespond(withSuccess("{" + OK + ",\"store_transaction\":["
                        + "{\"success_trans_id\":5001,\"trans_id\":1001,\"confirmed\":true,\"commission_value\":\"300000\"},"
                        + "{\"success_trans_id\":5002,\"trans_id\":1002,\"confirmed\":true,\"commission_value\":\"7500\"}]}",
                        MediaType.APPLICATION_JSON));

        var pending = provider.charge(ChargeRequest.withToken(splits(full), "card-token", ACCOUNT));
        var outcome = provider.confirmCharge(pending.transactionIds(), null);

        assertThat(outcome.successTransIds()).containsExactly("5001", "5002");
        // The reported commission is the expected card fee on each part: 3 000 + 75 so'm.
        assertThat(outcome.commission()).isEqualTo(full.atmosFee()).isEqualTo(307_500L);
        server.verify();
    }

    @Test
    void aMinimumBookingIsTheSameBulkWithTheServiceFeeInsideTheMinimum() {
        CardFeeSplit minimum = CardFeeSplit.withPlatformFee(5_000_000L, 500_000L, BPS);
        expectToken(server);
        server.expect(requestTo(BASE + "/merchant/bulk/pay/create"))
                .andExpect(jsonPath("$.params[0].amount").value(4_500_000))
                .andExpect(jsonPath("$.params[1].amount").value(500_000))
                .andExpect(jsonPath("$.params[1].store_id").value(900))
                .andRespond(withSuccess("{" + OK + ",\"transaction_id\":[1001,1002]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/merchant/bulk/pay/pre-apply"))
                .andRespond(withSuccess("{" + OK + "}", MediaType.APPLICATION_JSON));

        provider.charge(ChargeRequest.withToken(splits(minimum), "card-token", ACCOUNT));

        server.verify();
    }

    @Test
    void theRemainderIsASinglePaymentAllTheOwnersWithOneRentalLine() {
        CardFeeSplit rest = CardFeeSplit.toOwner(15_500_000L, BPS);
        expectToken(server);
        server.expect(requestTo(BASE + "/merchant/pay/create"))
                .andExpect(jsonPath("$.store_id").value(501))
                .andExpect(jsonPath("$.amount").value(15_500_000))
                .andExpect(jsonPath("$.account").value(ACCOUNT))
                .andExpect(jsonPath("$.ofd_items.length()").value(1))
                .andExpect(jsonPath("$.ofd_items[0].ofd_code").value(RENTAL))
                .andExpect(jsonPath("$.ofd_items[0].amount").value(15_500_000))
                .andRespond(withSuccess("{" + OK + ",\"transaction_id\":1001}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/merchant/pay/pre-apply"))
                .andRespond(withSuccess("{" + OK + "}", MediaType.APPLICATION_JSON));

        assertThat(provider.charge(ChargeRequest.withToken(splits(rest), "card-token", ACCOUNT)).transactionIds())
                .containsExactly("1001");
        server.verify();
    }

    @Test
    void aTeamsMinimumHoldIsTwoItemsTheOwnersPartAndExactlyTheFee() {
        CardFeeSplit join = CardFeeSplit.withPlatformFee(5_000_000L, 2_500_000L, BPS);
        expectToken(server);
        server.expect(requestTo(BASE + "/hold/multiple/create"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].store_id").value("501"))
                .andExpect(jsonPath("$.items[0].amount").value("2500000"))
                .andExpect(jsonPath("$.items[1].store_id").value("900"))
                .andExpect(jsonPath("$.items[1].amount").value("2500000"))
                .andRespond(withSuccess("{" + OK + ",\"parent_id\":3001}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/hold/multiple/apply/3001"))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withSuccess("{" + OK + ",\"parent_id\":3001,\"items\":[]}", MediaType.APPLICATION_JSON));

        HoldOutcome created = provider.hold(new HoldRequest(splits(join), "card-token", "a", 600));
        provider.confirmHold(created.holdId(), null);

        server.verify();
    }

    @Test
    void theCaptureSendsTheReceiptsTwoLinesAndKeepsTheReceiptLink() {
        expectToken(server);
        server.expect(requestTo(BASE + "/hold/3001"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.amount").doesNotExist())                 // always all of it
                .andExpect(jsonPath("$.ofd_items.length()").value(2))
                .andExpect(jsonPath("$.ofd_items[0].ofd_code").value(RENTAL))
                .andExpect(jsonPath("$.ofd_items[0].amount").value(10_000_000))
                .andExpect(jsonPath("$.ofd_items[1].ofd_code").value(SERVICE))
                .andExpect(jsonPath("$.ofd_items[1].amount").value(2_500_000))
                .andRespond(withSuccess("{" + OK + ",\"store_transaction\":{\"success_trans_id\":6001,"
                        + "\"commission_value\":\"187500\"},\"ofd_url\":\"https://ofd.example/r/1\"}",
                        MediaType.APPLICATION_JSON));

        HoldOutcome captured = provider.captureHold("3001",
                List.of(Split.owner(null, 10_000_000L), Split.platform(2_500_000L)));

        assertThat(captured.ofdUrl()).isEqualTo("https://ofd.example/r/1");
        assertThat(captured.commission()).isEqualTo(187_500L);
        server.verify();
    }

    @Test
    void withoutOfdCodesNoReceiptLinesAreSentAnywhere() {
        properties.getAtmos().setOfdCodeService(null);
        expectToken(server);
        server.expect(requestTo(BASE + "/hold/3001"))
                .andExpect(jsonPath("$.ofd_items").doesNotExist())
                .andRespond(withSuccess("{" + OK + "}", MediaType.APPLICATION_JSON));

        provider.captureHold("3001", List.of(Split.owner(null, 10_000_000L)));

        server.verify();
    }

    @Test
    void stagingWithoutAPlatformRecipientPaysOurStoreOnceWithBothReceiptLines() {
        properties.getAtmos().setPlatformRecipientId("");
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer staging = MockRestServiceServer.bindTo(builder).build();
        AtmosPaymentProvider onStaging = on(builder, "staging", "atmos");
        expectToken(staging);
        staging.expect(requestTo(BASE + "/merchant/pay/create"))
                .andExpect(jsonPath("$.store_id").value(777))
                .andExpect(jsonPath("$.amount").value(20_500_000))
                .andExpect(jsonPath("$.ofd_items.length()").value(2))
                .andExpect(jsonPath("$.ofd_items[0].amount").value(20_000_000))
                .andExpect(jsonPath("$.ofd_items[1].amount").value(500_000))
                .andRespond(withSuccess("{" + OK + ",\"transaction_id\":1001}", MediaType.APPLICATION_JSON));
        staging.expect(requestTo(BASE + "/merchant/pay/pre-apply"))
                .andRespond(withSuccess("{" + OK + "}", MediaType.APPLICATION_JSON));

        onStaging.charge(ChargeRequest.withToken(
                splits(CardFeeSplit.withPlatformFee(20_500_000L, 500_000L, BPS)), "card-token", ACCOUNT));

        staging.verify();
    }

    @Test
    void productionWithoutAPlatformRecipientDoesNotStart() {
        properties.getAtmos().setPlatformRecipientId("");
        AtmosPaymentProvider onProd = on(RestClient.builder(), "prod", "atmos");

        assertThatThrownBy(onProd::requireConfiguration)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ATMOS_PLATFORM_RECIPIENT_ID");
    }
}
