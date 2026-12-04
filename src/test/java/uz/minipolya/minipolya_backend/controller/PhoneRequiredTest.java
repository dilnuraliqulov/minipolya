package uz.minipolya.minipolya_backend.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.repository.BookingRepository;
import uz.minipolya.minipolya_backend.repository.GameRepository;
import uz.minipolya.minipolya_backend.repository.OwnerApplicationRepository;
import uz.minipolya.minipolya_backend.repository.PaymentRepository;
import uz.minipolya.minipolya_backend.repository.StadiumRepository;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 409 PHONE_REQUIRED on every action that needs a verified phone — before any row is written
 * or the payment provider is called — and never on browsing or adding a card.
 */
@DatabaseTest
class PhoneRequiredTest {

    private static final String STADIUM = """
            {"name":"Phoneless Arena","address":"Yunusobod 4","format":"5x5","surfaceType":"artificial",
             "openTime":"08:00","closeTime":"23:00","pricePerHour":15000000,"district":"Yunusobod",
             "phone":"+998901234567","latitude":41.365,"longitude":69.285}
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private TestData data;
    @Autowired
    private BookingRepository bookings;
    @Autowired
    private GameRepository games;
    @Autowired
    private PaymentRepository payments;
    @Autowired
    private OwnerApplicationRepository applications;
    @Autowired
    private StadiumRepository stadiums;

    private User player;
    private String token;
    private Stadium stadium;
    private String startsAt;

    @BeforeEach
    void setUp() {
        player = data.userWithoutPhone("No Phone");
        token = data.bearer(player);
        stadium = data.stadium(data.owner("Pitch Owner"), "Gate Arena");
        startsAt = OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).withHour(10).withMinute(0).withSecond(0).withNano(0)
                .toString();
    }

    private void expectPhoneRequired(MockHttpServletRequestBuilder request, String body) throws Exception {
        long bookingsBefore = bookings.count();
        long gamesBefore = games.count();
        long paymentsBefore = payments.count();
        long stadiumsBefore = stadiums.count();
        long applicationsBefore = applications.count();

        mvc.perform(request.header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("PHONE_REQUIRED"));

        assertThat(bookings.count()).isEqualTo(bookingsBefore);
        assertThat(games.count()).isEqualTo(gamesBefore);
        assertThat(payments.count()).isEqualTo(paymentsBefore);
        assertThat(stadiums.count()).isEqualTo(stadiumsBefore);
        assertThat(applications.count()).isEqualTo(applicationsBefore);
    }

    @Test
    void creatingABookingNeedsAVerifiedPhone() throws Exception {
        expectPhoneRequired(post("/api/bookings"), """
                {"stadiumId":"%s","startsAt":"%s","cardId":"%s","paymentOption":"FULL"}
                """.formatted(stadium.getId(), startsAt, UUID.randomUUID()));
    }

    @Test
    void creatingARecurringBookingNeedsAVerifiedPhone() throws Exception {
        expectPhoneRequired(post("/api/booking-series"), """
                {"stadiumId":"%s","dayOfWeek":2,"startTime":"10:00"}
                """.formatted(stadium.getId()));
    }

    @Test
    void creatingAGameNeedsAVerifiedPhone() throws Exception {
        expectPhoneRequired(post("/api/games"), """
                {"stadiumId":"%s","type":"team_vs_team","maxPlayers":10,"startsAt":"%s","teamAId":"%s","cardId":"%s"}
                """.formatted(stadium.getId(), startsAt, UUID.randomUUID(), UUID.randomUUID()));
    }

    @Test
    void joiningAGameNeedsAVerifiedPhone() throws Exception {
        var game = data.teamGame(stadium, data.user("Creator"), OffsetDateTime.now(ZoneOffset.UTC).plusDays(3));
        expectPhoneRequired(post("/api/games/" + game.getId() + "/join"), """
                {"gameId":"%s","side":"b","teamId":"%s","cardId":"%s"}
                """.formatted(game.getId(), UUID.randomUUID(), UUID.randomUUID()));
    }

    @Test
    void ownerRegistrationNeedsAVerifiedPhone() throws Exception {
        expectPhoneRequired(post("/api/owner/stadiums"), STADIUM);
        expectPhoneRequired(post("/api/owner-applications"), """
                {"businessName":"Arena LLC","businessAddress":"Yunusobod 4","phone":"+998901234567","stadiumCount":1}
                """);
    }

    @Test
    void browsingAndAddingACardNeedNoPhone() throws Exception {
        mvc.perform(get("/api/stadiums").header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(get("/api/stadiums/" + stadium.getId()).header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(get("/api/users/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phoneVerified").value(false));
        mvc.perform(post("/api/cards").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cardNumber\":\"8600123412340010\",\"expiry\":\"12/29\"}"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("PHONE_REQUIRED"));
    }

    @Test
    void aUserWithAVerifiedPhoneIsNotStoppedByTheGate() throws Exception {
        String verified = data.bearer(data.user("Has Phone"));
        mvc.perform(post("/api/owner-applications").header("Authorization", verified)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"businessName\":\"Arena LLC\",\"businessAddress\":\"Yunusobod 4\",\"phone\":\"+998901234567\",\"stadiumCount\":1}"))
                .andExpect(status().isOk());
    }
}
