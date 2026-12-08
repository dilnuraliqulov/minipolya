package uz.minipolya.minipolya_backend.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

/** TEAM_ALREADY_PLAYING speaks the leader's language; an unknown or missing one is uz. */
class TeamAlreadyPlayingExceptionTest {

    @Test
    void theMessageIsInTheLeadersLanguage() {
        assertThat(new TeamAlreadyPlayingException("uz").getMessage())
                .isEqualTo("Jamoangizning bu vaqtda boshqa oʻyini bor");
        assertThat(new TeamAlreadyPlayingException("ru").getMessage())
                .isEqualTo("У вашей команды в это время уже есть другая игра");
        assertThat(new TeamAlreadyPlayingException("en").getMessage())
                .isEqualTo("Your team already has another game at this time");
    }

    @Test
    void anUnknownLanguageIsUzbekAndTheAnswerIsA409() {
        TeamAlreadyPlayingException ex = new TeamAlreadyPlayingException(null);
        assertThat(ex.getMessage()).isEqualTo("Jamoangizning bu vaqtda boshqa oʻyini bor");
        assertThat(new TeamAlreadyPlayingException("de").getMessage()).isEqualTo(ex.getMessage());
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ex.getCode()).isEqualTo("TEAM_ALREADY_PLAYING");
    }
}
