package uz.minipolya.minipolya_backend.provider.atmos;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.provider.AtmosCodes;
import uz.minipolya.minipolya_backend.provider.CardMask;
import uz.minipolya.minipolya_backend.provider.BoundCard;
import uz.minipolya.minipolya_backend.provider.CardBindingStart;
import uz.minipolya.minipolya_backend.provider.ChargeOutcome;
import uz.minipolya.minipolya_backend.provider.ChargeRequest;
import uz.minipolya.minipolya_backend.provider.HoldCancelledException;
import uz.minipolya.minipolya_backend.provider.HoldExpiredException;
import uz.minipolya.minipolya_backend.provider.HoldOutcome;
import uz.minipolya.minipolya_backend.provider.HoldRequest;
import uz.minipolya.minipolya_backend.provider.PaymentProvider;
import uz.minipolya.minipolya_backend.provider.PaymentProviderException;
import uz.minipolya.minipolya_backend.provider.PendingCharge;
import uz.minipolya.minipolya_backend.provider.ProviderCheck;
import uz.minipolya.minipolya_backend.provider.ProviderStatus;
import uz.minipolya.minipolya_backend.provider.ProviderTimeoutException;
import uz.minipolya.minipolya_backend.provider.Split;
import uz.minipolya.minipolya_backend.provider.TransactionClosedException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The real ATMOS client ({@code https://docs.atmos.uz/ru/}), active only under the
 * {@code atmos} profile. Every amount is tiyin.
 *
 * <p><b>Auth.</b> {@code POST /token} with Basic auth (consumer key:secret) and
 * {@code grant_type=client_credentials}; the token is cached until {@code expires_in}
 * minus five minutes, and a 401 refreshes it once and retries the call.
 *
 * <p><b>Answers.</b> {@code result.code == "OK"} is success. Declines (insufficient funds,
 * blocked or expired card) on confirmation are FAILED outcomes; {@code STPIMS-ERR-092}
 * (transaction closed) and {@code -145} (hold cancelled) / {@code -144} (hold expired) are
 * our own exceptions; every other code is a {@link PaymentProviderException} carrying it —
 * logged, never shown raw to a player. A call that times out is a
 * {@link ProviderTimeoutException}: never assumed failed, never sent again.
 *
 * <p><b>Logging.</b> A request body is never logged. A response body is logged only when ATMOS
 * did not answer OK, on one line with the method, path, HTTP status, result code and
 * description, and with every card field redacted by name first ({@link AtmosSafeBody}).
 * Card numbers, expiry dates, SMS codes, card tokens, credentials, the access token and phone
 * numbers are never logged.
 *
 * <p>Where the docs contradict themselves this follows their examples; each such spot is a
 * {@code TODO(ATMOS)} naming the open question.
 */
@Slf4j
@Component
@Profile("atmos")
public class AtmosPaymentProvider implements PaymentProvider {

    static final String OK = "OK";
    static final String TRANSACTION_CLOSED = AtmosCodes.TRANSACTION_CLOSED;
    /** A second reverse of the same transaction: gone either way, so "closed" as well. */
    static final String ALREADY_REVERSED = AtmosCodes.ALREADY_REVERSED;
    static final String HOLD_CANCELLED = AtmosCodes.HOLD_CANCELLED;
    static final String HOLD_EXPIRED = AtmosCodes.HOLD_EXPIRED;
    /** "холдирование не подтверждено": a hold that was created and never applied. */
    static final String HOLD_NOT_CONFIRMED = AtmosCodes.HOLD_NOT_CONFIRMED;
    /** Codes that mean the card was declined: a FAILED outcome, not an error. */
    static final Set<String> DECLINES = Set.of(
            "STPIMS-ERR-057", // insufficient funds
            "STPIMS-ERR-112", // insufficient balance
            "STPIMS-ERR-058", // card blocked
            "STPIMS-ERR-079", // card not activated
            "STPIMS-ERR-067", // card expired
            "STPIMS-ERR-090", // card not found / wrong expiry
            // F10: refusals at apply that are answers, not unknowns. Left out, they were a
            // PaymentProviderException after the charge was created, so the payment sat in
            // processing for the reconcile job although no money had moved.
            "STPIMS-ERR-088", // card blocked
            AtmosCodes.WRONG_OTP // "OTP код указан неверно"
    );
    /**
     * TODO(ATMOS): the docs give "111111" as the OTP to send when applying a payment or hold
     * made with a card token (no SMS is sent then). Confirm this is right for production.
     */
    static final String TOKEN_OTP = "111111";
    /**
     * Codes that are an answer rather than a problem, so that reading the log for a real
     * refusal is not reading past every hold that was released as asked.
     */
    private static final Set<String> EXPECTED_CODES = Set.of(
            TRANSACTION_CLOSED, ALREADY_REVERSED, HOLD_CANCELLED, HOLD_EXPIRED, HOLD_NOT_CONFIRMED);
    private static final long TOKEN_MARGIN_SECONDS = 300;

    private final AppProperties.Atmos config;
    private final RestClient http;
    private final Clock clock;
    private final AtmosRecipientField recipientField;
    private final boolean fallbackToOwnStore;
    private final boolean production;
    private final ObjectMapper json = JsonMapper.builder().build();

    private String accessToken;
    private Instant accessTokenExpiresAt = Instant.EPOCH;

    public AtmosPaymentProvider(AppProperties appProperties,
                                @Qualifier("atmosRestClientBuilder") RestClient.Builder builder,
                                Clock clock,
                                Environment environment) {
        this.config = appProperties.getAtmos();
        this.http = builder.baseUrl(config.getBaseUrl() == null ? "" : config.getBaseUrl()).build();
        this.clock = clock;
        this.recipientField = AtmosRecipientField.of(config.getRecipientField());
        // Only a staging test server may pay itself instead of a recipient it does not know,
        // and prod is named explicitly so that no combination of profiles can turn it on there.
        this.production = environment.acceptsProfiles(Profiles.of("prod"));
        this.fallbackToOwnStore = environment.acceptsProfiles(Profiles.of("staging")) && !production;
    }

    /**
     * Fails the startup, naming every missing variable, rather than the first payment.
     *
     * <p>These four are what no ATMOS call can be made without, so the profile cannot run
     * without them. {@code ATMOS_PLATFORM_RECIPIENT_ID} is not one of them: it is the one
     * value a sandbox is usually given last, and without it only the platform's own split
     * of a team-game fee fails ({@link #recipientOf}) — every ordinary booking, which the
     * platform takes nothing from, is paid and refunded as usual. It is logged as missing
     * here, loudly, so it is not a surprise later.
     *
     * <p>{@code RequiredEnvironmentPostProcessor} checks the same four from the environment
     * before any bean exists, which is where a deployed server normally meets this; this
     * runs on the bound {@code app.atmos.*} values, however they were set.
     */
    @PostConstruct
    public void requireConfiguration() {
        Map<String, String> required = new LinkedHashMap<>();
        required.put("ATMOS_BASE_URL", config.getBaseUrl());
        required.put("ATMOS_CONSUMER_KEY", config.getConsumerKey());
        required.put("ATMOS_CONSUMER_SECRET", config.getConsumerSecret());
        required.put("ATMOS_STORE_ID", config.getStoreId());
        List<String> missing = required.entrySet().stream()
                .filter(e -> e.getValue() == null || e.getValue().isBlank())
                .map(Map.Entry::getKey)
                .toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("The atmos profile is on but these environment variables are not set: "
                    + String.join(", ", missing));
        }
        if (platformRecipientMissing()) {
            if (production) {
                // Every team game's creation and join would be refused: in production that is a
                // feature switched off by accident, not a setting still to come.
                throw new IllegalStateException("The prod profile needs ATMOS_PLATFORM_RECIPIENT_ID: without it "
                        + "no team game can be created or joined (the platform's fee has nowhere to go).");
            }
            log.warn("ATMOS_PLATFORM_RECIPIENT_ID is not set: a team game's platform fee cannot be collected "
                    + "until it is. Ordinary bookings are unaffected.");
        }
        log.info("AtmosPaymentProvider is active: environment={} storeId={} recipientField={} receipts={}",
                AtmosEnvironment.of(config.getEnvironment()).value(), config.getStoreId(),
                recipientField.field(), receiptsOn());
        if (fallbackToOwnStore) {
            log.warn("Staging: a payment whose recipient has no ATMOS id will be paid to our own store "
                    + "instead of failing. Never on a production server.");
        }
    }

    private boolean platformRecipientMissing() {
        return config.getPlatformRecipientId() == null || config.getPlatformRecipientId().isBlank();
    }

    /**
     * Asks for a <b>fresh</b> access token (never the cached one), which is the smallest
     * call that proves all four of the network, the base URL, the consumer key and the
     * secret. Nothing is charged and nothing is stored.
     *
     * <p>Never throws: a refused, timed-out or unreachable provider comes back as a
     * {@link ProviderCheck} that is not ok, carrying the code. An unexpected exception is
     * logged by its type alone — its message could hold a URL or a credential.
     */
    @Override
    public ProviderCheck check() {
        String host = ProviderCheck.hostOf(config.getBaseUrl());
        // Which side of ATMOS these credentials are for. The sandbox answers on the same
        // host as production, so this is configured, not guessed (AtmosEnvironment).
        String environment = AtmosEnvironment.of(config.getEnvironment()).value();
        try {
            token(true);
            return ProviderCheck.ok(ProviderCheck.ATMOS, host, environment);
        } catch (PaymentProviderException ex) {
            log.warn("ATMOS provider check failed: code={}", ex.getCode());
            return ProviderCheck.failed(ProviderCheck.ATMOS, host, environment, ex.getCode());
        } catch (ProviderTimeoutException ex) {
            log.warn("ATMOS provider check timed out");
            return ProviderCheck.failed(ProviderCheck.ATMOS, host, environment, ProviderCheck.TIMEOUT);
        } catch (RuntimeException ex) {
            log.warn("ATMOS provider check could not be made: {}", ex.getClass().getSimpleName());
            return ProviderCheck.failed(ProviderCheck.ATMOS, host, environment, ProviderCheck.UNREACHABLE);
        }
    }

    // ---- Cards ----

    @Override
    public CardBindingStart bindCardInit(String cardNumber, String expiry) {
        ObjectNode body = json.createObjectNode()
                .put("card_number", digitsOf(cardNumber))
                .put("expiry", toAtmosExpiry(expiry));
        JsonNode answer = call("bind-card/init", HttpMethod.POST, "/partner/bind-card/init", body);
        requireOk(answer, "bind-card/init");
        return new CardBindingStart(answer.path("transaction_id").asString(), answer.path("phone").asString(null));
    }

    /**
     * ATMOS has no resend for a card binding: {@code merchant/pay/retry-otp} is for a
     * <em>payment</em> being confirmed by SMS, and the docs say so ("Данный метод работает
     * только для транзакций"). Re-running {@code bind-card/init} would need the card number,
     * which we never keep, so this is refused with {@link AtmosCodes#RESEND_UNSUPPORTED} and
     * the player enters the card again.
     */
    @Override
    public CardBindingStart resendBindingCode(String bindingId) {
        throw new PaymentProviderException(AtmosCodes.RESEND_UNSUPPORTED, "ATMOS cannot resend a binding code");
    }

    @Override
    public BoundCard bindCardConfirm(String bindingId, String otp) {
        ObjectNode body = withId(json.createObjectNode(), "transaction_id", bindingId).put("otp", otp);
        JsonNode answer = call("bind-card/confirm", HttpMethod.POST, "/partner/bind-card/confirm", body);
        requireOk(answer, "bind-card/confirm");
        // The docs' example nests the card under "data"; read it flat too, in case an
        // older gateway answers the way the parameter table reads.
        JsonNode card = answer.has("data") ? answer.path("data") : answer;
        return new BoundCard(card.path("card_token").asString(), card.path("card_id").asString(),
                maskPan(card.path("pan").asString("")), fromAtmosExpiry(card.path("expiry").asString("")),
                card.path("card_holder").asString(null));
    }

    @Override
    public void removeCard(String cardId, String cardToken) {
        ObjectNode body = withId(json.createObjectNode(), "id", cardId).put("token", cardToken);
        requireOk(call("remove-card", HttpMethod.POST, "/partner/remove-card", body), "remove-card");
    }

    // ---- Charges ----

    /**
     * One recipient is a <b>single payment</b> ({@code pay/create} → {@code pay/pre-apply}
     * → {@code pay/apply}); several are a <b>multi-transaction</b> ({@code bulk/...}). The
     * docs describe the two as separate flows, and an ordinary booking pays one recipient —
     * the stadium owner, since the platform takes nothing from a booking — so it takes the
     * documented single path rather than a bulk of one.
     *
     * <p>Either way the card is sent at pre-apply: a token confirms with the fixed OTP, a
     * card number makes ATMOS send the cardholder an SMS code.
     */
    @Override
    public PendingCharge charge(ChargeRequest request) {
        List<Split> splits = payable(request.splits(), "payment " + request.account());
        // The staging fallback collapses the splits into one payment to our own store; its
        // receipt still names each part (rental and service fee), as the real payment would.
        List<Split> receipt = splits.size() == 1 ? request.splits() : null;
        return splits.size() == 1 ? singleCharge(request, splits.getFirst(), receipt) : bulkCharge(request, splits);
    }

    /**
     * The splits as they can actually be paid.
     *
     * <p>Normally they are themselves, and a recipient with no ATMOS id is refused: money
     * that cannot reach the person it is owed to must not be taken. On a <b>staging</b> test
     * server that refusal would block the thing staging exists for — walking a real ATMOS
     * payment end to end — because an owner's recipient id is entered by an admin after the
     * contract is signed, and a sandbox platform id arrives later still. So there, and only
     * there, the splits collapse into one payment of the same total to our own store, with a
     * warning naming the payment.
     *
     * <p>Never under {@code prod}: {@link #fallbackToOwnStore} is false there whatever else
     * is active, so {@link #recipientOf} refuses as before. The money is then ours rather
     * than the owner's, which is exactly why it may only happen where no real money moves.
     */
    private List<Split> payable(List<Split> splits, String what) {
        if (!fallbackToOwnStore || recipientsKnown(splits)) {
            return splits;
        }
        long total = splits.stream().mapToLong(Split::amount).sum();
        log.warn("Staging fallback: {} has a recipient with no ATMOS id, so its {} split(s) are paid to "
                + "our own store as one payment of {} tiyin. Nobody is paid out by this.",
                what, splits.size(), total);
        return List.of(Split.owner(config.getStoreId(), total));
    }

    private boolean recipientsKnown(List<Split> splits) {
        return splits.stream().allMatch(split -> split.platform()
                ? !platformRecipientMissing()
                : split.recipientId() != null && !split.recipientId().isBlank());
    }

    /**
     * {@code pay/create} with the one recipient, then {@code pay/pre-apply}.
     *
     * <p>TODO(ATMOS): {@code create} names the store being paid and {@code pre-apply} /
     * {@code apply} name ours, which is how the bulk flow reads; the docs show one
     * {@code store_id} per call without saying whose. Also: the parameter table says
     * {@code account} "takes a numeric value" while every example is text ({@code "user_1"}).
     * Ours is the payment id, which is what keeps ATMOS from taking the same payment twice.
     */
    private PendingCharge singleCharge(ChargeRequest request, Split split, List<Split> receipt) {
        ObjectNode create = recipient(json.createObjectNode(), split)
                .put("account", request.account())
                .put("amount", split.amount());
        if (receiptsOn()) {
            create.set("ofd_items", ofdItems(receipt == null ? List.of(split) : receipt));
        }
        // The shape of the request, so a refusal further down the flow can be compared with
        // deploy/atmos-smoke.sh without guessing: which store pay/create names (the recipient
        // under store_id, our own under terminal_id), and whether fiscal lines went with it.
        // Ids and flags only — never a body, a card or a token.
        log.info("ATMOS single payment: account={} createStore={} recipientField={} receipts={} amount={}",
                request.account(), create.path("store_id").asString("?"), recipientField.field(),
                receiptsOn(), split.amount());
        JsonNode created = call("pay/create", HttpMethod.POST, "/merchant/pay/create", create);
        requireOk(created, "pay/create");
        String id = created.path("transaction_id").asString(null);
        if (id == null || id.isBlank()) {
            throw new PaymentProviderException("NO_TRANSACTION", "ATMOS created no transaction");
        }

        ObjectNode preApply = withId(json.createObjectNode(), "store_id", config.getStoreId());
        withId(preApply, "transaction_id", id);
        putCard(preApply, request);
        JsonNode preApplied = call("pay/pre-apply", HttpMethod.POST, "/merchant/pay/pre-apply", preApply);
        requireOkUnlessDeclined(preApplied, request, "pay/pre-apply");
        return new PendingCharge(List.of(id), request.cardToken() == null);
    }

    /**
     * {@code bulk/pay/create} with one item per split, then {@code bulk/pay/pre-apply}.
     *
     * <p>TODO(ATMOS): the create table puts {@code store_id} in each params item but the
     * example has one at the top; recipients differ per split, so it is sent per item here.
     * The example sends {@code amount} as a number, so do we. Whether {@code ofd_items} may
     * be sent per item in a bulk payment is undocumented, and so is paying a multi-transaction
     * with a card number rather than a token: the bulk pre-apply example shows only
     * {@code card_token}, while the single-payment one shows both.
     */
    private PendingCharge bulkCharge(ChargeRequest request, List<Split> splits) {
        ObjectNode create = withId(json.createObjectNode(), "store_id", config.getStoreId());
        ArrayNode params = create.putArray("params");
        for (Split split : splits) {
            ObjectNode item = recipient(params.addObject(), split)
                    .put("account", request.account())
                    .put("amount", split.amount())
                    .put("details", detailsOf(split));
            if (receiptsOn()) {
                item.set("ofd_items", ofdItems(split));
            }
        }
        JsonNode created = call("bulk/pay/create", HttpMethod.POST, "/merchant/bulk/pay/create", create);
        requireOk(created, "bulk/pay/create");
        List<String> ids = new ArrayList<>();
        created.path("transaction_id").forEach(id -> ids.add(id.asString()));
        if (ids.isEmpty()) {
            throw new PaymentProviderException("NO_TRANSACTION", "ATMOS created no transaction");
        }

        ObjectNode preApply = withId(json.createObjectNode(), "store_id", config.getStoreId());
        ids.forEach(id -> preApply.withArray("transaction_id").add(asNumber(id)));
        putCard(preApply, request);
        JsonNode preApplied = call("bulk/pay/pre-apply", HttpMethod.POST, "/merchant/bulk/pay/pre-apply", preApply);
        requireOkUnlessDeclined(preApplied, request, "bulk/pay/pre-apply");
        return new PendingCharge(ids, request.cardToken() == null);
    }

    /** A token, or the card number and expiry — never both; ATMOS then sends the SMS code. */
    private void putCard(ObjectNode body, ChargeRequest request) {
        if (request.cardToken() != null) {
            body.put("card_token", request.cardToken());
        } else {
            body.put("card_number", digitsOf(request.cardNumber())).put("expiry", toAtmosExpiry(request.expiry()));
        }
    }

    /** A decline at pre-apply is an answer, not a refusal: no money has moved either way. */
    private void requireOkUnlessDeclined(JsonNode answer, ChargeRequest request, String operation) {
        String code = codeOf(answer);
        if (DECLINES.contains(code)) {
            // Declined before any money moved: the confirmation will fail the same way.
            log.info("ATMOS pre-apply declined: account={} code={}", request.account(), code);
            return;
        }
        requireOk(answer, operation);
    }

    /** One transaction is {@code pay/apply}, several are {@code bulk/pay/apply}. */
    @Override
    public ChargeOutcome confirmCharge(List<String> transactionIds, String otp) {
        boolean single = transactionIds.size() == 1;
        String operation = single ? "pay/apply" : "bulk/pay/apply";
        String path = single ? "/merchant/pay/apply" : "/merchant/bulk/pay/apply";
        ObjectNode body = withId(json.createObjectNode(), "store_id", config.getStoreId())
                .put("otp", otp == null ? TOKEN_OTP : otp);
        if (single) {
            withId(body, "transaction_id", transactionIds.getFirst());
        } else {
            transactionIds.forEach(id -> body.withArray("transaction_id").add(asNumber(id)));
        }
        JsonNode answer = call(operation, HttpMethod.POST, path, body);
        String code = codeOf(answer);
        if (DECLINES.contains(code)) {
            log.info("ATMOS charge declined: transactions={} code={}", transactionIds, code);
            return ChargeOutcome.failed(code);
        }
        if (AtmosCodes.isUnavailable(code)) {
            // Observed in the sandbox: STPIMS-ERR-041 ("Проблема соединения") to an apply
            // whose money ATMOS had in fact taken — pay/get says "paid" seconds later. So
            // this is not a failure and the card is never charged again: the payment stays
            // processing and PaymentSettler asks pay/get at once (the job later, if needed).
            log.warn("ATMOS could not answer {}: store={} transactions={} code={}. The money may have "
                    + "moved; the payment stays processing and is settled by asking pay/get.",
                    operation, config.getStoreId(), transactionIds, code);
        }
        requireOk(answer, operation);
        return outcomeOf(answer);
    }

    /**
     * What became of one transaction, asked after an answer was lost.
     *
     * <p>The docs' own example answers {@code STPIMS-ERR-092} ("Транзакция закрыта")
     * while carrying a complete, confirmed transaction with its {@code success_trans_id} — so
     * here the <b>transaction is the answer, not the code</b>. Taking the code at face value
     * would report a payment that had gone through as given back, and the reconcile job would
     * eventually fail a booking the player had paid for. Only when the answer carries no
     * transaction to read is "closed" all we know.
     *
     * <p>TODO(ATMOS): confirm that a closed-and-confirmed transaction is one that was paid
     * rather than one that was reversed; the docs list no status values for {@code pay/get},
     * which is also why {@code confirmed=true} is what "paid" is read from.
     */
    @Override
    public ChargeOutcome getCharge(String transactionId) {
        ObjectNode body = withId(withId(json.createObjectNode(), "store_id", config.getStoreId()),
                "transaction_id", transactionId);
        JsonNode answer = call("pay/get", HttpMethod.POST, "/merchant/pay/get", body);
        String code = codeOf(answer);
        if (DECLINES.contains(code)) {
            return ChargeOutcome.failed(code);
        }
        if (TRANSACTION_CLOSED.equals(code)) {
            ChargeOutcome asRead = outcomeOf(answer);
            return asRead.succeeded() ? asRead
                    : new ChargeOutcome(ProviderStatus.REVERSED, List.of(), null, null, code);
        }
        requireOk(answer, "pay/get");
        return outcomeOf(answer);
    }

    /**
     * {@code transaction_id} here is the {@code success_trans_id} the apply answered with,
     * and the whole transaction goes back: no {@code hold_amount} is sent, because there is
     * no partial refund anywhere in this application.
     */
    @Override
    public void reverse(String successTransId, String reason) {
        ObjectNode body = withId(json.createObjectNode(), "transaction_id", successTransId);
        if (reason != null) {
            body.put("reason", reason);
        }
        requireOk(call("pay/reverse", HttpMethod.POST, "/merchant/pay/reverse", body), "pay/reverse");
    }

    // ---- Holds ----

    /**
     * {@code POST /hold/multiple/create}: one item per split, each
     * {@code store_id} / {@code account} / {@code payment_details} / {@code amount} as the
     * docs' example has it, under a top-level {@code card_token} and {@code duration}. The
     * amount, the duration <b>and the store id</b> go as strings, which is what every hold
     * example in the docs quotes — and what keeps a store id like {@code "0001"} from being
     * sent as the number 1.
     *
     * <p>Every hold takes this path, a single split included: which id a <em>single</em>
     * hold's follow-up calls would take is the same open question as below, and one shape
     * through create → apply → capture → release is one shape to be sure of.
     * {@code POST /hold/create} and {@code PUT /hold/apply/{id}} are therefore documented but
     * not called here; {@code deploy/atmos-smoke.sh --hold} exercises both, so the sandbox can
     * say whether they differ.
     *
     * <p>TODO(ATMOS): whether capture, cancel and get take the {@code parent_id} or each
     * item's {@code hold_id} is undocumented — the parent id is used throughout, and the
     * smoke test tries both.
     */
    @Override
    public HoldOutcome hold(HoldRequest request) {
        ObjectNode body = json.createObjectNode()
                .put("card_token", request.cardToken())
                .put("duration", String.valueOf(request.durationMinutes()));
        ArrayNode items = body.putArray("items");
        for (Split split : payable(request.splits(), "hold " + request.account())) {
            holdRecipient(items.addObject(), split)
                    .put("account", request.account())
                    .put("payment_details", detailsOf(split))
                    .put("amount", String.valueOf(split.amount()));
        }
        JsonNode answer = call("hold/multiple/create", HttpMethod.POST, "/hold/multiple/create", body);
        requireOk(answer, "hold/multiple/create");
        OffsetDateTime till = OffsetDateTime.now(clock).plusMinutes(request.durationMinutes());
        return new HoldOutcome(answer.path("parent_id").asString(), ProviderStatus.PENDING, till, null, null);
    }

    /**
     * {@code PUT /hold/multiple/apply/{id}}, the OTP in the body — {@code 111111} for a card
     * token, as the docs say, and the hold id in the path, never in the body.
     *
     * <p>The answer carries a {@code result} <b>per item</b> beside the top-level one, and the
     * docs do not say whether one item can fail under an OK envelope. It is read as if it can:
     * an item answering a decline code fails the whole hold, because half a team's money held
     * is not the hold that was asked for, and any other item code is refused like a top-level
     * one. The hold then lasts only as long as its <b>earliest</b> {@code hold_till} — the
     * items get one each, milliseconds apart in the docs' own example, and believing the
     * latest would be believing the money is still there after the first item let go of it.
     */
    @Override
    public HoldOutcome confirmHold(String holdId, String otp) {
        ObjectNode body = json.createObjectNode().put("otp", otp == null ? TOKEN_OTP : otp);
        JsonNode answer = call("hold/multiple/apply", HttpMethod.PUT, "/hold/multiple/apply/" + holdId, body);
        String code = firstNotOk(answer);
        if (DECLINES.contains(code)) {
            log.info("ATMOS hold declined: holdId={} code={}", holdId, code);
            return new HoldOutcome(holdId, ProviderStatus.FAILED, null, null, code);
        }
        requireCode(code, "hold/multiple/apply");
        OffsetDateTime till = null;
        for (JsonNode item : answer.path("items")) {
            OffsetDateTime itemTill = parseTime(item.path("hold_till"));
            if (itemTill != null && (till == null || itemTill.isBefore(till))) {
                till = itemTill;
            }
        }
        return new HoldOutcome(holdId, ProviderStatus.HELD, till, null, null);
    }

    /**
     * {@code POST /hold/{id}}: the money the hold reserved is taken. Always all of it — the
     * docs allow an {@code amount} no larger than the one held, but there is no partial
     * capture anywhere in this application, so none is sent.
     *
     * <p>No {@code ofd_items} either, although the capture — not the create — is where the
     * docs put a hold's fiscal lines: a multiple hold's receipt would have to be split per
     * item, and this method is given no amounts to split by. It is listed as an open
     * question; a team game's receipt is the one thing holds do not produce.
     */
    @Override
    public HoldOutcome captureHold(String holdId) {
        return captureHold(holdId, List.of());
    }

    /**
     * {@code POST /hold/{id}} with the receipt's lines: the docs' own capture sample sends
     * {@code ofd_items} (name, ofd_code, amount) in the body, though the parameter table does not
     * list it. Sent only when both IKPU codes are configured, one line per split; still never an
     * {@code amount} (no partial capture in this application). The answer's {@code ofd_url} is
     * kept.
     */
    @Override
    public HoldOutcome captureHold(String holdId, List<Split> receipt) {
        ObjectNode body = json.createObjectNode();
        if (receiptsOn() && receipt != null && !receipt.isEmpty()) {
            body.set("ofd_items", ofdItems(receipt));
        }
        JsonNode answer = call("hold capture", HttpMethod.POST, "/hold/" + holdId, body);
        requireOk(answer, "hold capture");
        String ofdUrl = answer.hasNonNull("ofd_url") ? answer.path("ofd_url").asString() : null;
        return new HoldOutcome(holdId, ProviderStatus.CAPTURED, null, commissionOf(transactionsOf(answer)), null,
                ofdUrl);
    }

    /**
     * {@code DELETE /hold/{id}} with {@code send_cancel_sms=true}: the cardholder is told
     * their money has been let go, which is what a player whose game fell through expects.
     *
     * <p><b>{@code STPIMS-ERR-145} is this call's success.</b> The docs' own sample answer to
     * the cancellation is {@code result.code = "STPIMS-ERR-145"} ("холдирование
     * отменено"), so reading this envelope the way every other call's is read turned
     * every release that worked into a {@link HoldCancelledException} — and a release that
     * throws is a release the caller has to decide about, for money that is already back.
     * Here the code <em>is</em> the confirmation: {@code OK} and {@code -145} are both a hold
     * that is gone, and so is {@code -144} (it had lapsed on its own). Only {@code -143}
     * ("холдирование не отменено") and any other code are a release that did not happen.
     */
    @Override
    public HoldOutcome releaseHold(String holdId) {
        ObjectNode body = json.createObjectNode().put("send_cancel_sms", true);
        JsonNode answer = call("hold release", HttpMethod.DELETE, "/hold/" + holdId, body);
        String code = codeOf(answer);
        if (OK.equals(code) || HOLD_CANCELLED.equals(code) || HOLD_EXPIRED.equals(code)) {
            return new HoldOutcome(holdId, ProviderStatus.RELEASED, null, null, OK.equals(code) ? null : code);
        }
        requireOk(answer, "hold release");
        return new HoldOutcome(holdId, ProviderStatus.RELEASED, null, null, null);
    }

    /**
     * {@code GET /hold/{id}}, with no body.
     *
     * <p>{@code -144} (lapsed) and {@code -145} (cancelled) are a hold that is gone; {@code -142}
     * ("холдирование не подтверждено") is one that was created and never applied, which is
     * {@code PENDING}, not an error. An OK answer is read from its {@code store_transaction}
     * (an object, or an array for a multiple hold — every item must agree):
     * <ul>
     *   <li>a {@code success_trans_id} is a debit that went through: {@code CAPTURED}. This is
     *       what keeps a capture whose answer was lost from being recorded as released (F6);</li>
     *   <li>{@code confirmed=true} without one is money reserved and not taken: {@code HELD};</li>
     *   <li>anything else: {@code PENDING}.</li>
     * </ul>
     *
     * <p>TODO(ATMOS): hold statuses are not documented, and neither is what this call answers
     * after a capture. Until the sandbox shows it ({@code deploy/atmos-smoke.sh --hold}), a hold
     * that is not reported held or captured after a capture was asked for is left
     * {@code needs_review} by the services, never assumed released.
     */
    @Override
    public HoldOutcome getHold(String holdId) {
        JsonNode answer = call("hold get", HttpMethod.GET, "/hold/" + holdId, null);
        String code = codeOf(answer);
        if (HOLD_CANCELLED.equals(code) || HOLD_EXPIRED.equals(code)) {
            return new HoldOutcome(holdId, ProviderStatus.RELEASED, null, null, code);
        }
        if (HOLD_NOT_CONFIRMED.equals(code)) {
            return new HoldOutcome(holdId, ProviderStatus.PENDING, null, null, code);
        }
        requireOk(answer, "hold get");
        List<JsonNode> transactions = transactionsOf(answer);
        if (transactions.isEmpty()) {
            return new HoldOutcome(holdId, ProviderStatus.PENDING, null, null, null);
        }
        boolean allDebited = transactions.stream().allMatch(AtmosPaymentProvider::debited);
        if (allDebited) {
            return new HoldOutcome(holdId, ProviderStatus.CAPTURED, null, commissionOf(transactions), null);
        }
        boolean allConfirmed = transactions.stream().allMatch(t -> t.path("confirmed").asBoolean(false));
        return new HoldOutcome(holdId, allConfirmed ? ProviderStatus.HELD : ProviderStatus.PENDING, null, null, null);
    }

    /** A transaction that carries a success id: money taken, not merely reserved. */
    private static boolean debited(JsonNode transaction) {
        JsonNode id = transaction.path("success_trans_id");
        if (id.isMissingNode() || id.isNull()) {
            return false;
        }
        String text = id.asString("").trim();
        return !text.isEmpty() && !"0".equals(text);
    }

    // ---- HTTP ----

    /**
     * One authorised call; a 401 refreshes the token once and tries again.
     *
     * <p>The retry is made after the catch block rather than inside it, so that its own
     * timeout is mapped like any other: an exception thrown inside a {@code catch} is not
     * caught by its own {@code try}, and a timeout escaping here as a transport exception
     * would be read as "it failed" instead of "we do not know", which is the one mistake
     * that must never be made about a payment.
     */
    private JsonNode call(String operation, HttpMethod method, String path, JsonNode body) {
        try {
            return answered(operation, method, path, send(method, path, body, false));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() != 401) {
                throw httpError(operation, method, path, ex);
            }
            log.info("ATMOS answered HTTP 401 to {} {}; refreshing the token once", method, path);
        } catch (ResourceAccessException ex) {
            throw timedOut(operation, ex);
        } catch (JacksonException ex) {
            throw unreadable(operation, ex);
        }
        try {
            return answered(operation, method, path, send(method, path, body, true));
        } catch (RestClientResponseException again) {
            throw httpError(operation, method, path, again);
        } catch (ResourceAccessException again) {
            throw timedOut(operation, again);
        } catch (JacksonException again) {
            throw unreadable(operation, again);
        }
    }

    /**
     * Every answer ATMOS does not call {@code OK}, written down in full: the method, the
     * path, the HTTP status, ATMOS's own result code and description, and the body with each
     * card field redacted ({@link AtmosSafeBody}). Codes that are an answer rather than a
     * problem — a closed transaction, a hold that has already gone — and a declined card are
     * the same line at INFO.
     *
     * <p>Until this existed the log said "ATMOS refused hold/multiple/create: code=HTTP_403"
     * and nothing else, which does not say whether the path was wrong, the request was
     * wrong, or the merchant account may not call that endpoint at all.
     */
    private JsonNode answered(String operation, HttpMethod method, String path, Answer answer) {
        String code = codeOf(answer.body());
        if (!OK.equals(code)) {
            String line = "ATMOS answered {}: {} {} -> HTTP {} code={} description={} body={}";
            if (EXPECTED_CODES.contains(code) || DECLINES.contains(code)) {
                log.info(line, operation, method, path, answer.status(), code,
                        descriptionOf(answer.body()), AtmosSafeBody.of(answer.raw()));
            } else {
                log.warn(line, operation, method, path, answer.status(), code,
                        descriptionOf(answer.body()), AtmosSafeBody.of(answer.raw()));
            }
        }
        return answer.body();
    }

    private ProviderTimeoutException timedOut(String operation, Throwable cause) {
        log.warn("ATMOS did not answer {} in time", operation);
        return new ProviderTimeoutException(operation, cause);
    }

    /**
     * An answer we cannot read is exactly as unknown as no answer at all — a gateway error
     * page in place of JSON says nothing about whether the money moved — so it is the same
     * exception: the payment stays processing and is settled by asking later, never retried
     * blindly. The body is never logged; it could hold card data.
     */
    private ProviderTimeoutException unreadable(String operation, Throwable cause) {
        log.warn("ATMOS answered {} with something that is not JSON", operation);
        return new ProviderTimeoutException(operation, cause, "sent an answer we could not read");
    }

    /** One answer: the HTTP status, the body as it came, and that body read as JSON. */
    private record Answer(int status, String raw, JsonNode body) {
    }

    private Answer send(HttpMethod method, String path, JsonNode body, boolean freshToken) {
        String token = token(freshToken);
        RestClient.RequestBodySpec spec = http.method(method).uri(path)
                .headers(h -> h.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON);
        if (body != null) {
            spec.body(json.writeValueAsString(body));
        }
        ResponseEntity<String> response = spec.retrieve().toEntity(String.class);
        String raw = response.getBody();
        JsonNode read = raw == null || raw.isBlank() ? json.createObjectNode() : json.readTree(raw);
        return new Answer(response.getStatusCode().value(), raw, read);
    }

    /** The cached token, or a new one when it is due (or {@code force}). */
    synchronized String token(boolean force) {
        Instant now = clock.instant();
        if (!force && accessToken != null && now.isBefore(accessTokenExpiresAt)) {
            return accessToken;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        String basic = Base64.getEncoder().encodeToString(
                (config.getConsumerKey() + ":" + config.getConsumerSecret()).getBytes(StandardCharsets.UTF_8));
        String raw;
        try {
            // grant_type is in the query as well as the form: the docs' own call has both.
            raw = http.post().uri("/token?grant_type=client_credentials")
                    .header("Authorization", "Basic " + basic)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve().body(String.class);
        } catch (RestClientResponseException ex) {
            throw httpError("token", HttpMethod.POST, "/token?grant_type=client_credentials", ex);
        } catch (ResourceAccessException ex) {
            throw new ProviderTimeoutException("token", ex);
        }
        JsonNode answer;
        try {
            answer = json.readTree(raw);
        } catch (JacksonException ex) {
            // Nothing has been sent to ATMOS yet, so this is a plain refusal, not an unknown.
            throw new PaymentProviderException("TOKEN", "ATMOS answered the token call with something unreadable");
        }
        String fresh = answer.path("access_token").asString(null);
        if (fresh == null) {
            throw new PaymentProviderException("TOKEN", "ATMOS gave no access token");
        }
        long expiresIn = answer.path("expires_in").asLong(3600);
        accessToken = fresh;
        accessTokenExpiresAt = now.plusSeconds(Math.max(0, expiresIn - TOKEN_MARGIN_SECONDS));
        log.info("ATMOS access token obtained, valid {} s", expiresIn);
        return accessToken;
    }

    // ---- Answers ----

    private void requireOk(JsonNode answer, String operation) {
        requireCode(codeOf(answer), operation);
    }

    /**
     * One result code as the exception it means. The code has already been logged with its
     * method, path, HTTP status, description and body by {@link #answered}, so nothing is
     * written twice here.
     */
    private void requireCode(String code, String operation) {
        if (OK.equals(code)) {
            return;
        }
        throw switch (code) {
            case TRANSACTION_CLOSED, ALREADY_REVERSED -> new TransactionClosedException(code);
            case HOLD_CANCELLED -> new HoldCancelledException(code);
            case HOLD_EXPIRED -> new HoldExpiredException(code);
            default -> new PaymentProviderException(code, "ATMOS refused " + operation);
        };
    }

    private static String codeOf(JsonNode answer) {
        return answer.path("result").path("code").asString("MISSING_RESULT");
    }

    private static String descriptionOf(JsonNode answer) {
        return answer.path("result").path("description").asString("");
    }

    /**
     * The first code in an answer that is not OK: the envelope's own, or failing that the
     * first item's. A multiple hold answers one {@code result} per item beside the
     * envelope's, {@code null} at create time and a real one at apply time, so a missing or
     * null item result is not a failure — only a code that is there and is not OK.
     */
    private static String firstNotOk(JsonNode answer) {
        String code = codeOf(answer);
        if (!OK.equals(code)) {
            return code;
        }
        for (JsonNode item : answer.path("items")) {
            JsonNode result = item.path("result");
            if (result.isObject()) {
                String itemCode = result.path("code").asString(null);
                if (itemCode != null && !OK.equals(itemCode)) {
                    return itemCode;
                }
            }
        }
        return OK;
    }

    /**
     * A charge's transactions, read from whichever shape the answer has:
     * {@code store_transaction} is an <b>object</b> in a single payment and an <b>array</b> in
     * a multi-transaction, and {@code bulk/pay/create} calls it {@code store_transactions}.
     * The receipt URL is top-level in a single apply and per transaction elsewhere.
     *
     * <p>Confirmed means all of them are: one split of a team game left unconfirmed is not a
     * payment taken.
     */
    private ChargeOutcome outcomeOf(JsonNode answer) {
        List<JsonNode> transactions = transactionsOf(answer);
        List<String> successIds = new ArrayList<>();
        boolean allConfirmed = !transactions.isEmpty();
        String ofdUrl = answer.hasNonNull("ofd_url") ? answer.path("ofd_url").asString() : null;
        for (JsonNode txn : transactions) {
            allConfirmed &= txn.path("confirmed").asBoolean(false);
            if (!txn.path("success_trans_id").isNull() && !txn.path("success_trans_id").isMissingNode()) {
                successIds.add(txn.path("success_trans_id").asString());
            }
            if (ofdUrl == null && txn.hasNonNull("ofd_url")) {
                ofdUrl = txn.path("ofd_url").asString();
            }
        }
        if (!allConfirmed) {
            return ChargeOutcome.pending();
        }
        return new ChargeOutcome(ProviderStatus.SUCCESS, successIds, commissionOf(transactions), ofdUrl, null);
    }

    private static List<JsonNode> transactionsOf(JsonNode answer) {
        JsonNode node = answer.hasNonNull("store_transaction")
                ? answer.path("store_transaction")
                : answer.path("store_transactions");
        List<JsonNode> transactions = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(transactions::add);
        } else if (node.isObject()) {
            transactions.add(node);
        }
        return transactions;
    }

    /** {@code commission_value} comes as a string in the examples; summed over the transactions. */
    private static Long commissionOf(List<JsonNode> transactions) {
        long total = 0;
        boolean any = false;
        for (JsonNode txn : transactions) {
            String value = txn.path("commission_value").asString(null);
            if (value != null && !value.isBlank()) {
                total += Long.parseLong(value.trim());
                any = true;
            }
        }
        return any ? total : null;
    }

    /**
     * An HTTP status in place of an ATMOS answer, logged with the method, the path, the
     * status and the (redacted) body. The body is the only thing that tells an API gateway
     * refusing the resource ("no matching resource found", "resource forbidden") apart from
     * ATMOS itself refusing the request: the difference between a path we got wrong and an
     * endpoint this merchant account may not call. See
     * {@code docs/claude/atmos-endpoint-audit.md}.
     */
    private PaymentProviderException httpError(String operation, HttpMethod method, String path,
                                               RestClientResponseException ex) {
        log.warn("ATMOS refused {}: {} {} -> HTTP {} body={}", operation, method, path,
                ex.getStatusCode().value(), AtmosSafeBody.of(ex.getResponseBodyAsString()));
        return new PaymentProviderException("HTTP_" + ex.getStatusCode().value(),
                "ATMOS refused " + operation);
    }

    /**
     * Names the recipient of one split on a request.
     *
     * <p>With {@code store_id} (the default) the recipient <em>is</em> the store the item
     * names. With {@code terminal_id} it is the terminal, and {@code store_id} stays our own
     * merchant store, which is how the docs' single-payment example reads. Which of the two
     * ATMOS actually pays out on is {@link AtmosRecipientField}'s open question.
     */
    private ObjectNode recipient(ObjectNode node, Split split) {
        String id = recipientOf(split);
        if (recipientField == AtmosRecipientField.TERMINAL_ID) {
            withId(node, "store_id", config.getStoreId());
            // A string in every example, unlike store_id.
            return node.put("terminal_id", id);
        }
        return withId(node, "store_id", id);
    }

    /**
     * Names the recipient of one hold item. As {@link #recipient}, except that the ids go as
     * <b>strings</b>: every hold example in the docs quotes {@code store_id}, and a store id
     * written {@code "0001"} must not reach ATMOS as the number 1.
     */
    private ObjectNode holdRecipient(ObjectNode node, Split split) {
        String id = recipientOf(split);
        if (recipientField == AtmosRecipientField.TERMINAL_ID) {
            return node.put("store_id", config.getStoreId()).put("terminal_id", id);
        }
        return node.put("store_id", id);
    }

    private String recipientOf(Split split) {
        if (split.platform()) {
            if (platformRecipientMissing()) {
                throw new PaymentProviderException(AtmosCodes.RECIPIENT_MISSING,
                        "ATMOS_PLATFORM_RECIPIENT_ID is not set; the platform's split cannot be paid out");
            }
            return config.getPlatformRecipientId();
        }
        if (split.recipientId() == null || split.recipientId().isBlank()) {
            throw new PaymentProviderException(AtmosCodes.OWNER_NOT_CONNECTED,
                    "The stadium owner has no ATMOS recipient yet; card payments cannot be split to them");
        }
        return split.recipientId();
    }

    /** What the line is called on the statement and on the receipt. */
    private static String detailsOf(Split split) {
        return split.platform() ? "MiniPolya service" : "Pitch rental";
    }

    /** One fiscal receipt line for a split; only sent when both IKPU codes are configured. */
    private ArrayNode ofdItems(Split split) {
        return ofdItems(List.of(split));
    }

    /**
     * The fiscal receipt lines for these splits, one each: the pitch rental (IKPU
     * {@code ATMOS_OFD_CODE_RENTAL}) for the owner's part, the service fee
     * ({@code ATMOS_OFD_CODE_SERVICE}) for the platform's.
     */
    private ArrayNode ofdItems(List<Split> splits) {
        ArrayNode items = json.createArrayNode();
        for (Split split : splits) {
            items.addObject()
                    .put("ofd_code", split.platform() ? config.getOfdCodeService() : config.getOfdCodeRental())
                    .put("name", detailsOf(split))
                    .put("amount", split.amount());
        }
        return items;
    }

    private boolean receiptsOn() {
        return config.getOfdCodeRental() != null && !config.getOfdCodeRental().isBlank()
                && config.getOfdCodeService() != null && !config.getOfdCodeService().isBlank();
    }

    /** Puts an id as a number when it is one (the ATMOS examples send numbers), else as text. */
    private static ObjectNode withId(ObjectNode node, String field, String id) {
        if (id != null && id.matches("\\d{1,18}")) {
            return node.put(field, Long.parseLong(id));
        }
        return node.put(field, id);
    }

    /** Ids are numbers in the ATMOS examples; ours are strings. Sent as numbers when they are. */
    private JsonNode asNumber(String id) {
        if (id != null && id.matches("\\d{1,18}")) {
            return json.getNodeFactory().numberNode(Long.parseLong(id));
        }
        return json.getNodeFactory().stringNode(id);
    }

    private static String digitsOf(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }

    /** Ours is MM/YY; ATMOS wants YYMM. */
    static String toAtmosExpiry(String mmYy) {
        String d = digitsOf(mmYy);
        return d.length() == 4 ? d.substring(2) + d.substring(0, 2) : d;
    }

    /** ATMOS gives YYMM; ours is MM/YY. */
    static String fromAtmosExpiry(String yymm) {
        String d = digitsOf(yymm);
        return d.length() == 4 ? d.substring(2) + "/" + d.substring(0, 2) : null;
    }

    /** {@code 986009******1840} → {@code 9860 •••• •••• 1840}. */
    static String maskPan(String pan) {
        return CardMask.pan(pan);
    }

    private OffsetDateTime parseTime(JsonNode node) {
        if (node.isNumber()) {
            return OffsetDateTime.ofInstant(Instant.ofEpochMilli(node.asLong()), ZoneOffset.UTC);
        }
        String text = node.asString(null);
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text);
        } catch (RuntimeException ex) {
            return null; // TODO(ATMOS): hold_till's format is not documented
        }
    }

}
