package uz.minipolya.minipolya_backend.provider.fake;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.scheduler.GameCompletionJob;
import uz.minipolya.minipolya_backend.support.DatabaseTest;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link GameCompletionJob} against the real database: a played game becomes
 * {@code completed} and still counts in the team's "games played"; a game cancelled in the
 * meantime is left as it is.
 */
@DatabaseTest
class GameCompletionFlowTest extends FakeProviderFlowSupport {

    @Autowired
    private GameCompletionJob gameCompletionJob;

    private void expectGamesPlayed(User leader, UUID teamId, int count) throws Exception {
        mvc.perform(get("/api/teams/" + teamId).header("Authorization", data.bearer(leader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gamesPlayed").value(count));
    }

    /** A confirmed team game between two fresh teams; returns its id and team A's. */
    private UUID[] confirmedGame(User leaderA, User leaderB, int hour) throws Exception {
        UUID teamA = team(leaderA, leaderA.getName() + " Team");
        UUID gameId = createTeamGame(leaderA, teamA, addCard(leaderA, "8600123412341111"), slot(3, hour));
        join(leaderB, gameId, team(leaderB, leaderB.getName() + " Team"), addCard(leaderB, "8600123412342222"))
                .andExpect(status().isOk());
        assertThat(games.findById(gameId).orElseThrow().getStatus()).isEqualTo("confirmed");
        return new UUID[] {gameId, teamA};
    }

    /** Moves the game's hour into the past, as if it had been played. */
    private void played(UUID gameId) {
        games.flush();
        jdbc.update("UPDATE games SET starts_at = now() - interval '2 hours',"
                + " ends_at = now() - interval '1 hour' WHERE id = ?", gameId);
    }

    private String statusInDb(UUID gameId) {
        return jdbc.queryForObject("SELECT status FROM games WHERE id = ?", String.class, gameId);
    }

    @Test
    void aCompletedGameStillCountsAsPlayed() throws Exception {
        User leaderA = data.user("Played A");
        UUID[] game = confirmedGame(leaderA, data.user("Played B"), 18);
        UUID gameId = game[0];
        UUID teamA = game[1];
        expectGamesPlayed(leaderA, teamA, 0);

        played(gameId);
        expectGamesPlayed(leaderA, teamA, 1);

        gameCompletionJob.completePlayedGames();

        assertThat(statusInDb(gameId)).isEqualTo("completed");
        expectGamesPlayed(leaderA, teamA, 1);
    }

    @Test
    void aGameCancelledBeforeTheJobRunsIsNotCompleted() throws Exception {
        UUID gameId = confirmedGame(data.user("Cancelled A"), data.user("Cancelled B"), 19)[0];
        played(gameId);
        // Cancelled by another transaction before the job gets to it.
        jdbc.update("UPDATE games SET status = 'cancelled_slot_taken' WHERE id = ?", gameId);

        gameCompletionJob.completePlayedGames();

        assertThat(statusInDb(gameId)).isEqualTo("cancelled_slot_taken");
    }
}
