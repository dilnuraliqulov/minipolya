package uz.minipolya.minipolya_backend.telegram;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The deep-link payload of a /start (e.g. {@code game_<id>} from a team invite), passed to the
 * Mini App as {@code startapp}. Only payloads Telegram itself would accept go through.
 */
public final class StartPayloads {

    /** What Telegram allows in a start parameter. */
    static final Pattern VALID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private StartPayloads() {
    }

    /** The payload if Telegram would accept it as a start parameter, else empty. */
    public static Optional<String> valid(String payload) {
        return payload != null && VALID.matcher(payload).matches() ? Optional.of(payload) : Optional.empty();
    }
}
