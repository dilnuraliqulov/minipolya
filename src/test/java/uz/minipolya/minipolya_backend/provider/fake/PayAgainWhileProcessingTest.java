package uz.minipolya.minipolya_backend.provider.fake;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.repository.GameTeamRepository;
import uz.minipolya.minipolya_backend.support.DatabaseTest;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * H1, C2, C3: a payment whose answer never came (the fake's {@code 0093} card: {@code pay/get}
 * keeps saying pending) stays {@code processing}, and the thing it pays for stays unpaid. Paying
 * again then — another card, a second tap after the "being checked" screen — must not charge a
 * second time: 409 PAYMENT_IN_PROGRESS, and the second card is never touched.
 */
@DatabaseTest
class PayAgainWhileProcessingTest extends FakeProviderFlowSupport {

    private static final String NEVER_ANSWERS = "8600123412340093";

    @Autowired
    private GameTeamRepository gameTeams;

    @Test
    void aBookingRemainderStillProcessingCannotBePaidAgain() throws Exception {
        User player = data.user("Processing Remainder Player");
        UUID deposit = addCard(player, "8600123412347711");
        UUID bookingId = bookingId(book(player, deposit, "MINIMUM", slot(4, 9)).andExpect(status().isOk()));
        UUID unclear = addCard(player, NEVER_ANSWERS);
        UUID good = addCard(player, "9860123412347712");

        mvc.perform(post("/api/bookings/" + bookingId + "/pay-remainder").header("Authorization", data.bearer(player))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + unclear + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentState").value("processing"));
        assertThat(remainders(bookingId)).extracting(Payment::getStatus).containsExactly(Payment.Status.PROCESSING);

        mvc.perform(post("/api/bookings/" + bookingId + "/pay-remainder").header("Authorization", data.bearer(player))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + good + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));

        assertThat(remainders(bookingId)).hasSize(1);
        assertThat(balance(good)).isEqualTo(START);
    }

    @Test
    void aTeamRemainderStillProcessingCannotBePaidAgain() throws Exception {
        User leaderA = data.user("Processing Leader A");
        User leaderB = data.user("Processing Leader B");
        UUID cardA = addCard(leaderA, "8600123412347721");
        UUID cardB = addCard(leaderB, "9860123412347722");
        UUID gameId = createTeamGame(leaderA, team(leaderA, "Processing A"), cardA, slot(3, 15));
        join(leaderB, gameId, team(leaderB, "Processing B"), cardB).andExpect(status().isOk());
        UUID unclear = addCard(leaderB, NEVER_ANSWERS);
        UUID good = addCard(leaderB, "8600123412347723");

        mvc.perform(post("/api/games/" + gameId + "/pay-remainder").header("Authorization", data.bearer(leaderB))
                .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + unclear + "\"}"));
        UUID teamB = gameTeams.findByGameIdAndLeaderIdAndStatus(gameId, leaderB.getId(),
                uz.minipolya.minipolya_backend.entity.GameTeam.Status.ACTIVE).orElseThrow().getId();
        assertThat(teamRemainders(teamB)).extracting(Payment::getStatus).containsExactly(Payment.Status.PROCESSING);

        mvc.perform(post("/api/games/" + gameId + "/pay-remainder").header("Authorization", data.bearer(leaderB))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + good + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));

        assertThat(teamRemainders(teamB)).hasSize(1);
        assertThat(balance(good)).isEqualTo(START);
    }

    @Test
    void aGameShareStillProcessingCannotBePaidAgain() throws Exception {
        User creator = data.user("Processing Casual Creator");
        User player = data.user("Processing Casual Player");
        Game game = data.casualGame(stadium, creator, slot(5, 17));
        data.participant(game, player, GameParticipant.Side.A);
        UUID unclear = addCard(player, NEVER_ANSWERS);
        UUID good = addCard(player, "9860123412347731");

        mvc.perform(post("/api/games/" + game.getId() + "/pay").param("cardId", unclear.toString())
                        .header("Authorization", data.bearer(player)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("processing"));

        mvc.perform(post("/api/games/" + game.getId() + "/pay").param("cardId", good.toString())
                        .header("Authorization", data.bearer(player)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_IN_PROGRESS"));

        assertThat(payments.findAll()).filteredOn(p -> p.getGame() != null && p.getGame().getId().equals(game.getId())
                        && p.getPaymentType() == Payment.PaymentType.GAME_SHARE)
                .extracting(Payment::getStatus).containsExactly(Payment.Status.PROCESSING);
        assertThat(balance(good)).isEqualTo(START);
    }

    private List<Payment> remainders(UUID bookingId) {
        return payments.findByBookingId(bookingId).stream()
                .filter(p -> p.getPaymentType() == Payment.PaymentType.REMAINDER).toList();
    }

    private List<Payment> teamRemainders(UUID gameTeamId) {
        return payments.findByGameTeamId(gameTeamId).stream()
                .filter(p -> p.getPaymentType() == Payment.PaymentType.REMAINDER).toList();
    }
}
