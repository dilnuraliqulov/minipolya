package uz.minipolya.minipolya_backend.exception;

import org.springframework.http.HttpStatus;
import uz.minipolya.minipolya_backend.telegram.BotTexts;

/**
 * 409 {@code TEAM_ALREADY_PLAYING}: the team already has a live team game (waiting or
 * confirmed, the team on it or joining it) at an overlapping hour. One team plays one game an
 * hour — which also makes ten parallel taps on "Create" hold the card's money once.
 *
 * <p>The message is in the leader's language (uz / ru / en, key
 * {@code error.team_already_playing} of the bot texts).
 */
public class TeamAlreadyPlayingException extends CodedApiException {

    public static final String CODE = "TEAM_ALREADY_PLAYING";
    static final String TEXT_KEY = "error.team_already_playing";

    /** The bot texts, read once: this exception is thrown from services built by hand in tests too. */
    private static final class Texts {
        private static final BotTexts INSTANCE = new BotTexts();
    }

    /** @param language the leader's saved language; anything else means uz */
    public TeamAlreadyPlayingException(String language) {
        super(HttpStatus.CONFLICT, CODE, Texts.INSTANCE.get(BotTexts.language(language), TEXT_KEY), null);
    }
}
