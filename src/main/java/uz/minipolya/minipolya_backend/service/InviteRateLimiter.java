package uz.minipolya.minipolya_backend.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import uz.minipolya.minipolya_backend.exception.InviteRateLimitedException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * At most {@value #MAX_PER_MINUTE} invite look-ups and joins a minute per user and per
 * address (and per Telegram user in the bot), so invite codes cannot be guessed by trying
 * many. In memory: the app runs as one instance (see CLAUDE.md). A refusal is logged with
 * who and where, never with the code.
 */
@Slf4j
@Component
public class InviteRateLimiter {

    static final int MAX_PER_MINUTE = 10;
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final int SWEEP_THRESHOLD = 10_000;

    private final Clock clock;
    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();

    public InviteRateLimiter(Clock clock) {
        this.clock = clock;
    }

    /**
     * Counts one attempt against every key given (e.g. {@code user:<id>}, {@code ip:<addr>});
     * throws, counting nothing, when any of them has used up the minute.
     */
    public void acquire(String... keys) {
        Instant now = clock.instant();
        if (attempts.size() > SWEEP_THRESHOLD) {
            attempts.values().removeIf(window -> {
                synchronized (window) {
                    dropExpired(window, now);
                    return window.isEmpty();
                }
            });
        }
        for (String key : keys) {
            Deque<Instant> window = attempts.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (window) {
                dropExpired(window, now);
                if (window.size() >= MAX_PER_MINUTE) {
                    log.warn("[invite] refused: too many attempts ({})", String.join(", ", keys));
                    throw new InviteRateLimitedException(1);
                }
            }
        }
        for (String key : keys) {
            Deque<Instant> window = attempts.get(key);
            synchronized (window) {
                window.addLast(now);
            }
        }
    }

    /** Forgets every count. Tests only: the limiter is one bean shared by the whole context. */
    public void reset() {
        attempts.clear();
    }

    private static void dropExpired(Deque<Instant> window, Instant now) {
        Instant cutoff = now.minus(WINDOW);
        while (!window.isEmpty() && !window.peekFirst().isAfter(cutoff)) {
            window.pollFirst();
        }
    }
}
