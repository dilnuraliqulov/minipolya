package uz.minipolya.minipolya_backend.provider.fake;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uz.minipolya.minipolya_backend.entity.Booking;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.GameTeam;
import uz.minipolya.minipolya_backend.entity.Payment;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.support.DatabaseTest;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * C2, C3, H1: ten taps on "Pay" at the same moment take the card's money once — for a
 * booking's remainder, a team's remainder and a casual player's share. Then the database
 * itself: when the Java check is passed (a live row it does not count), the partial unique
 * index of changeset 062 refuses the second live payment before the provider is ever called,
 * and the player gets 409 PAYMENT_IN_PROGRESS, not a 500.
 *
 * <p>With the normal pool of 10: ten taps queued on one row lock hold every connection, and
 * the winner still needs one more (the fake provider's own transaction). The lock timeout
 * ({@code RowLock}) lets the queued taps go with a 409, and notifications wait for the commit,
 * so the winner is never starved.
 *
 * <p>Real threads and real commits, so this runs outside the rolled-back test transaction
 * and removes what it made. Every card number is new per run, so the fake provider's
 * operations on it are exactly this run's.
 */
@DatabaseTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DoubleTapPaymentRaceTest extends FakeProviderFlowSupport {

    private static final int TAPS = 10;

    private final List<User> created = new ArrayList<>();
    private final List<UUID> teamIds = new ArrayList<>();

    // ---- parallel taps ----

    @Test
    void tenParallelBookingRemaindersChargeOnce() throws Exception {
        User player = user("Race Remainder Player");
        UUID deposit = addCard(player, freshCard("8600"));
        UUID bookingId = bookingId(book(player, deposit, "MINIMUM", slot(4, 10)).andExpect(status().isOk()));
        UUID remainderCard = addCard(player, freshCard("9860"));

        List<Integer> statuses = tapTogether(() -> post("/api/bookings/" + bookingId + "/pay-remainder")
                .header("Authorization", data.bearer(player))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"cardId\":\"" + remainderCard + "\"}"));

        assertOneWinner(statuses);
        assertThat(providerCharges(remainderCard)).isEqualTo(1);
        List<Payment> remainders = payments.findByBookingId(bookingId).stream()
                .filter(p -> p.getPaymentType() == Payment.PaymentType.REMAINDER).toList();
        assertThat(remainders).hasSize(1);
        assertThat(remainders.getFirst().getStatus()).isEqualTo(Payment.Status.PAID);
        assertThat(balance(remainderCard)).isEqualTo(START - remainders.getFirst().getAmount());
        assertThat(bookings.findById(bookingId).orElseThrow().getPaymentStatus()).isEqualTo(Booking.PaymentStatus.PAID);
    }

    @Test
    void tenParallelTeamRemaindersChargeOnce() throws Exception {
        User leaderA = user("Race Leader A");
        User leaderB = user("Race Leader B");
        UUID cardA = addCard(leaderA, freshCard("8600"));
        UUID cardB = addCard(leaderB, freshCard("9860"));
        UUID gameId = createTeamGame(leaderA, newTeam(leaderA, "Race A"), cardA, slot(3, 12));
        join(leaderB, gameId, newTeam(leaderB, "Race B"), cardB).andExpect(status().isOk());
        UUID remainderCard = addCard(leaderB, freshCard("8600"));

        List<Integer> statuses = tapTogether(() -> post("/api/games/" + gameId + "/pay-remainder")
                .header("Authorization", data.bearer(leaderB))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"cardId\":\"" + remainderCard + "\"}"));

        assertOneWinner(statuses);
        assertThat(providerCharges(remainderCard)).isEqualTo(1);
        List<Payment> remainders = teamPayments(gameId, leaderB, Payment.PaymentType.REMAINDER);
        assertThat(remainders).hasSize(1);
        assertThat(remainders.getFirst().getStatus()).isEqualTo(Payment.Status.PAID);
        assertThat(balance(remainderCard)).isEqualTo(START - remainders.getFirst().getAmount());
    }

    @Test
    void tenParallelGameSharesChargeOnce() throws Exception {
        User creator = user("Race Casual Creator");
        User player = user("Race Casual Player");
        Game game = data.casualGame(stadium, creator, slot(5, 16));
        data.participant(game, player, GameParticipant.Side.A);
        UUID card = addCard(player, freshCard("8600"));

        List<Integer> statuses = tapTogether(() -> post("/api/games/" + game.getId() + "/pay")
                .param("cardId", card.toString())
                .header("Authorization", data.bearer(player)));

        assertOneWinner(statuses);
        assertThat(providerCharges(card)).isEqualTo(1);
        List<Payment> shares = shares(game.getId(), player);
        assertThat(shares).hasSize(1);
        assertThat(shares.getFirst().getStatus()).isEqualTo(Payment.Status.PAID);
        assertThat(balance(card)).isEqualTo(START - shares.getFirst().getAmount());
    }

    @Test
    void tenParallelTeamJoinsChargeOnce() throws Exception {
        User leaderA = user("Race Join Leader A");
        User leaderB = user("Race Join Leader B");
        UUID cardA = addCard(leaderA, freshCard("8600"));
        UUID gameId = createTeamGame(leaderA, newTeam(leaderA, "Race Join A"), cardA, slot(3, 16));
        UUID teamB = newTeam(leaderB, "Race Join B");
        UUID cardB = addCard(leaderB, freshCard("9860"));

        List<Integer> statuses = tapTogether(() -> post("/api/games/" + gameId + "/join")
                .header("Authorization", data.bearer(leaderB))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"gameId\":\"" + gameId + "\",\"side\":\"b\",\"teamId\":\"" + teamB
                        + "\",\"cardId\":\"" + cardB + "\"}"));

        assertOneWinner(statuses);
        assertThat(providerCharges(cardB)).isEqualTo(1);
        // One game team for B ever written, and one live join charge on it.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM game_teams WHERE game_id = ? AND team_id = ?",
                Long.class, gameId, teamB)).isEqualTo(1);
        List<Payment> charges = teamPayments(gameId, leaderB, Payment.PaymentType.TEAM_GAME);
        assertThat(charges).hasSize(1);
        assertThat(charges.getFirst().getStatus()).isEqualTo(Payment.Status.PAID);
        assertThat(balance(cardB)).isEqualTo(START - charges.getFirst().getAmount());
    }

    @Test
    void tenParallelTeamGameCreatesHoldOnce() throws Exception {
        User leader = user("Race Hold Leader");
        UUID teamId = newTeam(leader, "Race Hold");
        UUID card = addCard(leader, freshCard("8600"));
        OffsetDateTime startsAt = slot(4, 16);

        List<Integer> statuses = tapTogether(() -> post("/api/games")
                .header("Authorization", data.bearer(leader))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"stadiumId\":\"" + stadium.getId() + "\",\"type\":\"team_vs_team\",\"maxPlayers\":10,"
                        + "\"startsAt\":\"" + startsAt + "\",\"teamAId\":\"" + teamId + "\",\"cardId\":\"" + card + "\"}"));

        assertOneWinner(statuses);
        assertThat(statuses).filteredOn(s -> s != 200).allMatch(s -> s == 409);
        assertThat(providerOperations("HOLD", card)).isEqualTo(1);
        assertThat(providerCharges(card)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM games WHERE team_a_id = ?", Long.class, teamId))
                .isEqualTo(1);
        List<String> liveHolds = jdbc.queryForList("""
                SELECT p.status FROM payments p JOIN game_teams gt ON gt.id = p.game_team_id
                WHERE gt.team_id = ? AND p.payment_type = 'team_game' AND p.amount > 0
                """, String.class, teamId);
        assertThat(liveHolds).containsExactly("held");
    }

    @Test
    void aTeamCannotHoldForASecondGameInTheSameHour() throws Exception {
        User leader = user("Busy Team Leader");
        UUID teamId = newTeam(leader, "Busy");
        UUID card = addCard(leader, freshCard("8600"));
        createTeamGame(leader, teamId, card, slot(4, 18));

        MvcResult second = mvc.perform(post("/api/games").header("Authorization", data.bearer(leader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stadiumId\":\"" + stadium.getId() + "\",\"type\":\"team_vs_team\",\"maxPlayers\":10,"
                                + "\"startsAt\":\"" + slot(4, 18) + "\",\"teamAId\":\"" + teamId
                                + "\",\"cardId\":\"" + card + "\"}"))
                .andReturn();

        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertThat((String) JsonPath.read(second.getResponse().getContentAsString(), "$.code"))
                .isEqualTo("TEAM_ALREADY_PLAYING");
        assertThat((String) JsonPath.read(second.getResponse().getContentAsString(), "$.message"))
                .isEqualTo("Jamoangizning bu vaqtda boshqa oʻyini bor");
        assertThat(providerOperations("HOLD", card)).isEqualTo(1);
        // The next hour is free.
        createTeamGame(leader, teamId, card, slot(4, 19));
        assertThat(providerOperations("HOLD", card)).isEqualTo(2);
    }

    // ---- the database refuses a second live row before the provider is called ----

    @Test
    void theBookingIndexRefusesASecondLiveRemainderBeforeTheProviderIsCalled() throws Exception {
        User player = user("Index Remainder Player");
        UUID deposit = addCard(player, freshCard("8600"));
        UUID bookingId = bookingId(book(player, deposit, "MINIMUM", slot(4, 12)).andExpect(status().isOk()));
        // A live remainder the Java check does not count (return_pending), as a race would leave it.
        Booking booking = bookings.findById(bookingId).orElseThrow();
        data.save(liveRow(Payment.PaymentType.REMAINDER, player).booking(booking).build());
        UUID remainderCard = addCard(player, freshCard("9860"));

        MvcResult result = mvc.perform(post("/api/bookings/" + bookingId + "/pay-remainder")
                        .header("Authorization", data.bearer(player))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cardId\":\"" + remainderCard + "\"}"))
                .andReturn();

        assertPaymentInProgress(result);
        assertThat(providerCharges(remainderCard)).isZero();
        assertThat(balance(remainderCard)).isEqualTo(START);
    }

    @Test
    void theGameTeamIndexRefusesASecondLiveRemainderBeforeTheProviderIsCalled() throws Exception {
        User leaderA = user("Index Leader A");
        User leaderB = user("Index Leader B");
        UUID cardA = addCard(leaderA, freshCard("8600"));
        UUID cardB = addCard(leaderB, freshCard("9860"));
        UUID gameId = createTeamGame(leaderA, newTeam(leaderA, "Index A"), cardA, slot(3, 14));
        join(leaderB, gameId, newTeam(leaderB, "Index B"), cardB).andExpect(status().isOk());
        GameTeam teamB = gameTeamOf(gameId, leaderB);
        data.save(liveRow(Payment.PaymentType.REMAINDER, leaderB).game(teamB.getGame()).gameTeam(teamB).build());
        UUID remainderCard = addCard(leaderB, freshCard("8600"));

        MvcResult result = mvc.perform(post("/api/games/" + gameId + "/pay-remainder")
                        .header("Authorization", data.bearer(leaderB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cardId\":\"" + remainderCard + "\"}"))
                .andReturn();

        assertPaymentInProgress(result);
        assertThat(providerCharges(remainderCard)).isZero();
        assertThat(balance(remainderCard)).isEqualTo(START);
    }

    @Test
    void theShareIndexRefusesASecondLiveShareBeforeTheProviderIsCalled() throws Exception {
        User creator = user("Index Casual Creator");
        User player = user("Index Casual Player");
        Game game = data.casualGame(stadium, creator, slot(5, 18));
        data.participant(game, player, GameParticipant.Side.A);
        data.save(liveRow(Payment.PaymentType.GAME_SHARE, player).game(game).build());
        UUID card = addCard(player, freshCard("8600"));

        MvcResult result = mvc.perform(post("/api/games/" + game.getId() + "/pay")
                        .param("cardId", card.toString())
                        .header("Authorization", data.bearer(player)))
                .andReturn();

        assertPaymentInProgress(result);
        assertThat(providerCharges(card)).isZero();
        assertThat(balance(card)).isEqualTo(START);
    }

    // ---- helpers ----

    private User user(String name) {
        User user = data.user(name);
        created.add(user);
        return user;
    }

    private UUID newTeam(User leader, String name) throws Exception {
        UUID id = team(leader, name + " " + UUID.randomUUID().toString().substring(0, 6));
        teamIds.add(id);
        return id;
    }

    /** A card number no earlier run has bound: 16 digits, an ordinary (non-scenario) ending. */
    private static String freshCard(String prefix) {
        long middle = ThreadLocalRandom.current().nextLong(10_000_000L, 100_000_000L);
        return prefix + middle + "5555";
    }

    /** Every provider charge ever made on this saved card (the fake provider's own record). */
    private long providerCharges(UUID savedCardId) {
        return providerOperations("CHARGE", savedCardId);
    }

    /** Every provider operation of one kind ({@code CHARGE} / {@code HOLD}) ever made on this saved card. */
    private long providerOperations(String kind, UUID savedCardId) {
        String providerCardId = savedCards.findById(savedCardId).orElseThrow().getProviderCardId();
        return jdbc.queryForObject("SELECT count(*) FROM fake_payment_operations WHERE kind = ? AND card_id = ?",
                Long.class, kind, providerCardId);
    }

    /** {@link #TAPS} requests let go at the same instant; their HTTP statuses. */
    private List<Integer> tapTogether(java.util.function.Supplier<RequestBuilder> request) throws Exception {
        CyclicBarrier together = new CyclicBarrier(TAPS);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(TAPS);
        try {
            List<CompletableFuture<Integer>> taps = new ArrayList<>();
            for (int i = 0; i < TAPS; i++) {
                taps.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        together.await(30, TimeUnit.SECONDS);
                        return mvc.perform(request.get()).andReturn().getResponse().getStatus();
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                }, pool));
            }
            List<Integer> statuses = new ArrayList<>();
            for (CompletableFuture<Integer> tap : taps) {
                statuses.add(tap.get(120, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    /** Exactly one tap paid; every other one was refused as a client error (already paid / in progress). */
    private static void assertOneWinner(List<Integer> statuses) {
        assertThat(statuses).hasSize(TAPS);
        assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
        assertThat(statuses).filteredOn(s -> s != 200).allMatch(s -> s == 400 || s == 409);
    }

    private static void assertPaymentInProgress(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        String body = result.getResponse().getContentAsString();
        assertThat((String) JsonPath.read(body, "$.code")).isEqualTo("PAYMENT_IN_PROGRESS");
    }

    /** A live card row the services' own checks do not count, so only the index can stop the next one. */
    private static Payment.PaymentBuilder liveRow(Payment.PaymentType type, User user) {
        return Payment.builder()
                .user(user)
                .amount(1_000_000L)
                .ownerAmount(1_000_000L)
                .platformAmount(0L)
                .cardFeeExpected(0L)
                .commissionPercent(0)
                .method(Payment.Method.CARD)
                .paymentType(type)
                .provider(Payment.Provider.ATMOS)
                .providerTxnId("race-" + UUID.randomUUID())
                .status(Payment.Status.RETURN_PENDING);
    }

    private GameTeam gameTeamOf(UUID gameId, User leader) {
        UUID id = jdbc.queryForObject("SELECT id FROM game_teams WHERE game_id = ? AND leader_id = ? AND status = 'active'",
                UUID.class, gameId, leader.getId());
        return gameTeams.findById(id).orElseThrow();
    }

    private List<Payment> teamPayments(UUID gameId, User leader, Payment.PaymentType type) {
        return payments.findByGameTeamId(gameTeamOf(gameId, leader).getId()).stream()
                .filter(p -> p.getPaymentType() == type)
                .filter(p -> p.getAmount() > 0)
                .toList();
    }

    private List<Payment> shares(UUID gameId, User player) {
        return jdbc.queryForList("SELECT id FROM payments WHERE game_id = ? AND user_id = ? AND payment_type = 'game_share'",
                        UUID.class, gameId, player.getId()).stream()
                .map(id -> payments.findById(id).orElseThrow())
                .toList();
    }

    @org.springframework.beans.factory.annotation.Autowired
    private uz.minipolya.minipolya_backend.repository.GameTeamRepository gameTeams;

    /** These tests commit: remove everything they made, in foreign-key order. */
    @AfterEach
    void removeWhatWasCommitted() {
        UUID stadiumId = stadium.getId();
        List<UUID> users = new ArrayList<>(created.stream().map(User::getId).toList());
        users.add(owner.getId());
        String games = "SELECT id FROM games WHERE stadium_id = '" + stadiumId + "'";
        String stadiumBookings = "SELECT id FROM bookings WHERE stadium_id = '" + stadiumId + "'";
        String ofThisTest = "(booking_id IN (" + stadiumBookings + ") OR game_id IN (" + games + "))";

        List<UUID> entityIds = new ArrayList<>(jdbc.queryForList("SELECT id FROM payments WHERE " + ofThisTest, UUID.class));
        entityIds.addAll(jdbc.queryForList(stadiumBookings, UUID.class));
        entityIds.addAll(jdbc.queryForList(games, UUID.class));
        entityIds.addAll(teamIds);
        entityIds.add(stadiumId);
        for (UUID id : entityIds) {
            jdbc.update("DELETE FROM audit_log WHERE entity_id = ?", id);
        }
        jdbc.update("UPDATE game_participants SET payment_id = NULL WHERE game_id IN (" + games + ")");
        jdbc.update("UPDATE games SET booking_id = NULL WHERE stadium_id = ?", stadiumId);
        jdbc.update("DELETE FROM payments WHERE refund_of_payment_id IS NOT NULL AND " + ofThisTest);
        jdbc.update("DELETE FROM payments WHERE " + ofThisTest);
        jdbc.update("DELETE FROM bookings WHERE stadium_id = ?", stadiumId);
        jdbc.update("DELETE FROM games WHERE stadium_id = ?", stadiumId); // participants, messages, game teams cascade
        for (UUID teamId : teamIds) {
            jdbc.update("DELETE FROM teams WHERE id = ?", teamId); // members cascade
        }
        jdbc.update("DELETE FROM stadiums WHERE id = ?", stadiumId);
        for (UUID userId : users) {
            jdbc.update("DELETE FROM audit_log WHERE user_id = ? OR entity_id = ?", userId, userId);
            jdbc.update("DELETE FROM notifications WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM saved_cards WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM owner_legal_details WHERE user_id = ?", userId);
            jdbc.update("DELETE FROM users WHERE id = ?", userId);
        }
    }
}
