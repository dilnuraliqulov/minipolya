package uz.minipolya.minipolya_backend.controller;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import uz.minipolya.minipolya_backend.entity.Game;
import uz.minipolya.minipolya_backend.entity.GameParticipant;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.repository.GameRepository;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** GET /api/games/my?when=upcoming|past — the player's games split like the bookings (R29). */
@DatabaseTest
class MyGamesWhenFilterTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private TestData data;
    @Autowired
    private GameRepository games;

    private User player;
    private Stadium stadium;
    private Game lastWeek;
    private Game yesterdayConfirmed;
    private Game inAnHour;
    private Game tomorrow;
    private Game nextWeekCancelled;

    @BeforeEach
    void setUp() {
        player = data.user("Games When Player");
        stadium = data.photos(data.stadium(data.owner("Games When Owner"), "Games When Arena"), 2);
        OffsetDateTime hour = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS);
        lastWeek = withStatus(data.teamGame(stadium, player, hour.minusDays(7)), "completed");
        // Started but never marked completed: still past, by its start.
        yesterdayConfirmed = withStatus(data.teamGame(stadium, player, hour.minusDays(1)), "confirmed");
        inAnHour = withStatus(data.teamGame(stadium, player, hour.plusHours(1)), "confirmed");
        // The player is in this one as a participant, not its creator.
        tomorrow = data.casualGame(stadium, data.user("Games When Creator"), hour.plusDays(1));
        data.participant(tomorrow, player, GameParticipant.Side.A);
        nextWeekCancelled = withStatus(data.teamGame(stadium, player, hour.plusDays(7)), "cancelled_by_creator");
        // Someone else's game never shows.
        data.teamGame(stadium, data.user("Games When Stranger"), hour.plusDays(2));
    }

    private Game withStatus(Game game, String status) {
        game.setStatus(status);
        return games.save(game);
    }

    private List<String> ids(String query) throws Exception {
        String body = mvc.perform(get("/api/games/my" + query).header("Authorization", data.bearer(player)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.content[*].id");
    }

    private static List<String> idsOf(Game... list) {
        return Arrays.stream(list).map(g -> g.getId().toString()).toList();
    }

    @Test
    void upcomingIsWhatIsStillToBePlayedSoonestFirst() throws Exception {
        // nextWeekCancelled will not be played, so it is not upcoming.
        assertThat(ids("?when=upcoming")).containsExactlyElementsOf(idsOf(inAnHour, tomorrow));
    }

    @Test
    void pastIsWhatHasStartedOrEndedNewestFirst() throws Exception {
        assertThat(ids("?when=past"))
                .containsExactlyElementsOf(idsOf(nextWeekCancelled, yesterdayConfirmed, lastWeek));
    }

    @Test
    void withoutWhenItIsEverythingAsBeforeLatestStartFirst() throws Exception {
        assertThat(ids("")).containsExactlyElementsOf(
                idsOf(nextWeekCancelled, tomorrow, inAnHour, yesterdayConfirmed, lastWeek));
    }

    @Test
    void thePagesFollowTheOrder() throws Exception {
        assertThat(ids("?when=past&size=2&page=1")).containsExactlyElementsOf(idsOf(lastWeek));
        mvc.perform(get("/api/games/my?when=past&size=2").header("Authorization", data.bearer(player)))
                .andExpect(jsonPath("$.data.totalElements").value(3));
    }

    @Test
    void eachGameNamesItsStadiumsCoverPhotoAndFormat() throws Exception {
        String cover = stadium.getPhotos().stream()
                .min(java.util.Comparator.comparingInt(p -> p.getPosition())).orElseThrow().getUrl();
        mvc.perform(get("/api/games/my?when=upcoming").header("Authorization", data.bearer(player)))
                .andExpect(jsonPath("$.data.content[0].stadiumCoverPhotoUrl").value(cover))
                .andExpect(jsonPath("$.data.content[0].stadiumFormat").isNotEmpty());
    }

    @Test
    void anyOtherValueIs400() throws Exception {
        mvc.perform(get("/api/games/my?when=soon").header("Authorization", data.bearer(player)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid when"));
    }
}
