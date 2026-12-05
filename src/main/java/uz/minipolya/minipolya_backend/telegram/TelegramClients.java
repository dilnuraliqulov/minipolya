package uz.minipolya.minipolya_backend.telegram;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Which Telegram client each user last opened the Mini App in ("ios 8.0", "tdesktop 7.10"),
 * from the {@code X-Telegram-Client} header the Mini App sends with its sign-in and with the
 * signed contact. Only for the log line that says which path confirmed a phone: the bot's
 * contact update itself carries no client. Self-reported and never trusted for anything
 * else; in memory for a day (one instance, and a restart only means "unknown").
 */
@Component
public class TelegramClients {

    /** The header the Mini App sends: {@code <platform> <version>}. */
    public static final String HEADER = "X-Telegram-Client";
    public static final String UNKNOWN = "unknown";

    /** Platform and version only: letters, digits, dot, dash, underscore, one space. */
    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9_.-]{1,20}( [0-9.]{1,10})?$");
    private static final Duration KEEP = Duration.ofDays(1);
    private static final int MAX_ENTRIES = 50_000;

    private record Entry(String client, Instant at) {
    }

    private final Map<Long, Entry> clients = new ConcurrentHashMap<>();
    private final Clock clock;

    public TelegramClients(Clock clock) {
        this.clock = clock;
    }

    /** The header as safe log text, or "unknown" when absent or not a platform and version. */
    public static String describe(String header) {
        if (header == null) {
            return UNKNOWN;
        }
        String value = header.trim();
        return SAFE.matcher(value).matches() ? value : UNKNOWN;
    }

    public void remember(Long telegramId, String header) {
        String client = describe(header);
        if (telegramId == null || UNKNOWN.equals(client)) {
            return;
        }
        Instant now = clock.instant();
        if (clients.size() >= MAX_ENTRIES) {
            clients.values().removeIf(entry -> entry.at().isBefore(now.minus(KEEP)));
        }
        if (clients.size() < MAX_ENTRIES) {
            clients.put(telegramId, new Entry(client, now));
        }
    }

    /** The client this Telegram user last signed in from, or "unknown". */
    public String lastClient(Long telegramId) {
        Entry entry = telegramId == null ? null : clients.get(telegramId);
        if (entry == null || entry.at().isBefore(clock.instant().minus(KEEP))) {
            return UNKNOWN;
        }
        return entry.client();
    }
}
