package uz.minipolya.minipolya_backend.provider.fake;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.OwnerLegalDetails;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.support.DatabaseTest;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The card-payment kill switch ({@code platform_settings.card_payments_enabled}, changeset 066)
 * and the owner gate, end to end against the fake provider. Switched off, every path that would
 * start new card money answers 409 {@code CARD_PAYMENTS_DISABLED} before any row is written or
 * the provider is asked; an owner who cannot be paid answers 409 {@code OWNER_NOT_READY} the
 * same way. Never a 502. A walk-in still works, and money already under way still finishes.
 */
@DatabaseTest
class CardPaymentSwitchFlowTest extends FakeProviderFlowSupport {

    // ---- switched off: every new card payment refused before the provider ----

    @Test
    void aBookingIsRefusedAndNoPendingBookingIsLeftBehind() throws Exception {
        User player = data.user("Switch Player");
        UUID cardId = addCard(player, "8600123412341234");
        data.cardPaymentsOff();
        long operations = providerOperations();

        refusedAsDisabled(book(player, cardId, "FULL", slot(3, 18)));

        assertThat(bookings.findAll()).noneMatch(b -> b.getStadium().getId().equals(stadium.getId()));
        assertThat(providerOperations()).isEqualTo(operations);
        assertThat(balance(cardId)).isEqualTo(START);
    }

    @Test
    void theMessageIsInThePlayersLanguage() throws Exception {
        User player = data.user("Russian Player");
        player.setLanguage("ru");
        UUID cardId = addCard(player, "8600123412341234");
        data.cardPaymentsOff();

        book(player, cardId, "FULL", slot(3, 18))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CARD_PAYMENTS_DISABLED"))
                .andExpect(jsonPath("$.message").value("Оплата картой временно отключена. Попробуйте позже"));
    }

    @Test
    void payingAPendingBookingAgainIsRefused() throws Exception {
        User player = data.user("Retry Player");
        UUID cardId = addCard(player, "8600123412341234");
        Booking pending = data.booking(stadium, player, slot(3, 19), "pending");
        pending.setExpiresAt(OffsetDateTime.now().plusMinutes(10));
        bookings.saveAndFlush(pending);
        data.cardPaymentsOff();
        long operations = providerOperations();

        refusedAsDisabled(mvc.perform(post("/api/bookings/" + pending.getId() + "/pay")
                .header("Authorization", data.bearer(player))
                .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + cardId + "\"}")));

        assertThat(payments.findByBookingId(pending.getId())).isEmpty();
        assertThat(providerOperations()).isEqualTo(operations);
    }

    @Test
    void aBookingsRemainderIsRefused() throws Exception {
        User player = data.user("Remainder Player");
        UUID cardId = addCard(player, "8600123412345555");
        UUID bookingId = bookingId(book(player, cardId, "MINIMUM", slot(3, 20))
                .andExpect(jsonPath("$.data.paymentStatus").value("partially_paid")));
        data.cardPaymentsOff();
        long afterDeposit = balance(cardId);

        refusedAsDisabled(mvc.perform(post("/api/bookings/" + bookingId + "/pay-remainder")
                .header("Authorization", data.bearer(player))
                .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + cardId + "\"}")));

        assertThat(payments.findByBookingId(bookingId))
                .noneMatch(p -> p.getPaymentType() == Payment.PaymentType.REMAINDER);
        assertThat(balance(cardId)).isEqualTo(afterDeposit);
    }

    @Test
    void cardBindingIsRefusedAtEveryStep() throws Exception {
        User player = data.user("Binding Player");
        data.cardPaymentsOff();
        long operations = providerOperations();

        refusedAsDisabled(mvc.perform(post("/api/cards").header("Authorization", data.bearer(player))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"cardNumber\":\"8600123412341234\",\"expiry\":\"12/29\"}")));
        refusedAsDisabled(mvc.perform(post("/api/cards/resend").header("Authorization", data.bearer(player))
                .contentType(MediaType.APPLICATION_JSON).content("{\"bindingId\":\"b-1\"}")));
        refusedAsDisabled(mvc.perform(post("/api/cards/confirm").header("Authorization", data.bearer(player))
                .contentType(MediaType.APPLICATION_JSON).content("{\"bindingId\":\"b-1\",\"smsCode\":\"482913\"}")));

        assertThat(savedCards.findByUserIdAndIsActiveTrue(player.getId())).isEmpty();
        assertThat(providerOperations()).isEqualTo(operations);
    }

    @Test
    void aTeamGameIsNotCreatedAndNothingIsHeld() throws Exception {
        User leader = data.user("Create Leader");
        UUID cardId = addCard(leader, "8600123412344444");
        UUID teamId = team(leader, "Create Team");
        data.cardPaymentsOff();

        refusedAsDisabled(createTeamGameRequest(leader, teamId, cardId, slot(3, 15)));

        assertThat(games.findAll()).noneMatch(g -> g.getStadium().getId().equals(stadium.getId()));
        assertThat(balance(cardId)).isEqualTo(START);
    }

    @Test
    void joiningATeamGameIsRefusedAndTheGameGoesOnWaiting() throws Exception {
        User leaderA = data.user("Join Leader A");
        User leaderB = data.user("Join Leader B");
        UUID cardA = addCard(leaderA, "8600123412344444");
        UUID cardB = addCard(leaderB, "8600123412343333");
        UUID gameId = createTeamGame(leaderA, team(leaderA, "Join A"), cardA, slot(3, 16));
        UUID teamB = team(leaderB, "Join B");
        data.cardPaymentsOff();

        refusedAsDisabled(join(leaderB, gameId, teamB, cardB));

        assertThat(games.findById(gameId).orElseThrow().getStatus()).isEqualTo("open");
        assertThat(payments.findByGameId(gameId)).singleElement()
                .extracting(Payment::getStatus).isEqualTo(Payment.Status.HELD);
        assertThat(bookings.findAll()).noneMatch(b -> b.getStadium().getId().equals(stadium.getId()));
        assertThat(balance(cardB)).isEqualTo(START);
    }

    @Test
    void aTeamsRemainderIsRefused() throws Exception {
        User leaderA = data.user("Rest Leader A");
        User leaderB = data.user("Rest Leader B");
        UUID cardA = addCard(leaderA, "8600123412344444");
        UUID cardB = addCard(leaderB, "8600123412343333");
        UUID gameId = createTeamGame(leaderA, team(leaderA, "Rest A"), cardA, slot(3, 17));
        join(leaderB, gameId, team(leaderB, "Rest B"), cardB).andExpect(status().isOk());
        assertThat(games.findById(gameId).orElseThrow().getStatus()).isEqualTo("confirmed");
        data.cardPaymentsOff();
        long before = balance(cardA);

        refusedAsDisabled(mvc.perform(post("/api/games/" + gameId + "/pay-remainder")
                .header("Authorization", data.bearer(leaderA))
                .contentType(MediaType.APPLICATION_JSON).content("{\"cardId\":\"" + cardA + "\"}")));

        assertThat(payments.findByGameId(gameId))
                .noneMatch(p -> p.getPaymentType() == Payment.PaymentType.REMAINDER);
        assertThat(balance(cardA)).isEqualTo(before);
    }

    @Test
    void aCasualGameShareIsRefused() throws Exception {
        User player = data.user("Casual Player");
        UUID cardId = addCard(player, "8600123412341234");
        Game game = data.casualGame(stadium, player, slot(3, 14));
        data.cardPaymentsOff();

        refusedAsDisabled(mvc.perform(post("/api/games/" + game.getId() + "/pay").param("cardId", cardId.toString())
                .header("Authorization", data.bearer(player))));

        assertThat(payments.findByGameId(game.getId())).isEmpty();
    }

    // ---- switched off: what must keep working ----

    @Test
    void theOwnersWalkInStillWorks() throws Exception {
        data.cardPaymentsOff();

        mvc.perform(post("/api/owner/stadiums/" + stadium.getId() + "/bookings")
                        .header("Authorization", data.bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientName\":\"Aziz\",\"clientPhone\":\"+998901112233\",\"startsAt\":\""
                                + slot(2, 18) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("confirmed"));
    }

    @Test
    void aPaidBookingCancelledAfterTheSwitchIsStillRefundedInFull() throws Exception {
        User player = data.user("Refund Player");
        UUID cardId = addCard(player, "8600123412341234");
        UUID bookingId = bookingId(book(player, cardId, "FULL", slot(3, 18)).andExpect(status().isOk()));
        Payment paid = onlyPayment(bookingId, Payment.PaymentType.BOOKING);
        data.cardPaymentsOff();

        mvc.perform(post("/api/bookings/" + bookingId + "/cancel").header("Authorization", data.bearer(player)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("cancelled_by_user"));

        assertThat(payments.findById(paid.getId()).orElseThrow().getStatus()).isEqualTo(Payment.Status.REFUNDED);
        assertThat(balance(cardId)).isEqualTo(START);
    }

    @Test
    void anExistingHoldIsStillReleasedWhenTheWaitingGameIsCancelled() throws Exception {
        User leader = data.user("Hold Leader");
        UUID cardId = addCard(leader, "8600123412344444");
        UUID gameId = createTeamGame(leader, team(leader, "Hold Team"), cardId, slot(3, 15));
        assertThat(balance(cardId)).isLessThan(START);
        data.cardPaymentsOff();

        mvc.perform(delete("/api/games/" + gameId).header("Authorization", data.bearer(leader)))
                .andExpect(status().isOk());

        assertThat(games.findById(gameId).orElseThrow().getStatus()).startsWith("cancelled");
        assertThat(payments.findByGameId(gameId).getFirst().getStatus()).isEqualTo(Payment.Status.RELEASED);
        assertThat(balance(cardId)).isEqualTo(START);
    }

    @Test
    void theReconcileJobStillSettlesAPaymentLeftProcessing() throws Exception {
        User player = data.user("Reconcile Player");
        UUID cardId = addCard(player, "8600123412341234");
        UUID bookingId = bookingId(book(player, cardId, "FULL", slot(3, 21)).andExpect(status().isOk()));
        Payment paid = onlyPayment(bookingId, Payment.PaymentType.BOOKING);
        // As if the provider's answer had been lost: the money moved, our rows never heard.
        jdbc.update("UPDATE payments SET status = 'processing' WHERE id = ?", paid.getId());
        jdbc.update("UPDATE bookings SET status = 'pending', payment_status = 'unpaid', paid_amount = 0 WHERE id = ?",
                bookingId);
        data.cardPaymentsOff();

        reconcileService.reconcile(paid.getId());

        assertThat(payments.findById(paid.getId()).orElseThrow().getStatus()).isEqualTo(Payment.Status.PAID);
        assertThat(bookings.findById(bookingId).orElseThrow().getStatus()).isEqualTo("confirmed");
    }

    // ---- the owner gate ----

    @Test
    void aContractMovedBackToPendingStopsBookingsBeforeTheProvider() throws Exception {
        User player = data.user("Gate Player");
        UUID cardId = addCard(player, "8600123412341234");
        OwnerLegalDetails details = legalDetails.findById(owner.getId()).orElseThrow();
        details.setAtmosContractStatus(OwnerLegalDetails.ContractStatus.PENDING);
        legalDetails.saveAndFlush(details);
        long operations = providerOperations();

        refusedAsNotReady(book(player, cardId, "FULL", slot(3, 18)));

        assertThat(bookings.findAll()).noneMatch(b -> b.getStadium().getId().equals(stadium.getId()));
        assertThat(providerOperations()).isEqualTo(operations);
        assertThat(balance(cardId)).isEqualTo(START);
    }

    @Test
    void anOwnerWithoutATaxIdStopsTeamGames() throws Exception {
        User leader = data.user("Tin Leader");
        UUID cardId = addCard(leader, "8600123412344444");
        UUID teamId = team(leader, "Tin Team");
        // A row moved from the old users column (changeset 037): signed with a recipient, but
        // no legal type or tax id yet. The database keeps those two null together.
        OwnerLegalDetails details = legalDetails.findById(owner.getId()).orElseThrow();
        details.setLegalType(null);
        details.setTin(null);
        legalDetails.saveAndFlush(details);

        refusedAsNotReady(createTeamGameRequest(leader, teamId, cardId, slot(3, 15)));

        assertThat(games.findAll()).noneMatch(g -> g.getStadium().getId().equals(stadium.getId()));
        assertThat(balance(cardId)).isEqualTo(START);
    }

    @Test
    void anOwnerWithNoLegalDetailsAtAllStopsBookings() throws Exception {
        User player = data.user("No Details Player");
        UUID cardId = addCard(player, "8600123412341234");
        legalDetails.deleteById(owner.getId());
        legalDetails.flush();

        refusedAsNotReady(book(player, cardId, "FULL", slot(3, 18)));
    }

    // ---- helpers ----

    private static void refusedAsDisabled(ResultActions result) throws Exception {
        result.andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("CARD_PAYMENTS_DISABLED"))
                .andExpect(jsonPath("$.message").value("Karta orqali toʻlov hozircha oʻchirilgan. Keyinroq urinib koʻring"));
    }

    private static void refusedAsNotReady(ResultActions result) throws Exception {
        result.andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OWNER_NOT_READY"));
    }

    private ResultActions createTeamGameRequest(User leader, UUID teamId, UUID cardId, OffsetDateTime startsAt)
            throws Exception {
        return mvc.perform(post("/api/games").header("Authorization", data.bearer(leader))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"stadiumId\":\"" + stadium.getId() + "\",\"type\":\"team_vs_team\",\"maxPlayers\":10,"
                        + "\"startsAt\":\"" + startsAt + "\",\"teamAId\":\"" + teamId + "\",\"cardId\":\"" + cardId + "\"}"));
    }

    private long providerOperations() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM fake_payment_operations", Long.class);
        return count == null ? 0 : count;
    }
}
