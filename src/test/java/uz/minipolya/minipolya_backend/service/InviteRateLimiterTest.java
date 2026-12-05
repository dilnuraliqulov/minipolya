package uz.minipolya.minipolya_backend.service;

import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.exception.InviteRateLimitedException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Ten invite look-ups or joins a minute per key; a refusal counts nothing. */
class InviteRateLimiterTest {

    private Instant now = Instant.parse("2026-12-05T10:00:00Z");
    private final InviteRateLimiter limiter = new InviteRateLimiter(new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    });

    @Test
    void tenAMinuteThenRefusedUntilTheMinuteHasPassed() {
        for (int i = 0; i < 10; i++) {
            limiter.acquire("user:a", "ip:1");
        }
        assertThatThrownBy(() -> limiter.acquire("user:a", "ip:2"))
                .isInstanceOf(InviteRateLimitedException.class)
                .hasMessageContaining("Too many invite attempts");

        now = now.plus(Duration.ofSeconds(61));
        assertThatCode(() -> limiter.acquire("user:a", "ip:1")).doesNotThrowAnyException();
    }

    @Test
    void eachKeyCountsOnItsOwnAndARefusalCountsNothing() {
        for (int i = 0; i < 10; i++) {
            limiter.acquire("user:a", "ip:shared");
        }
        // ip:shared is used up, so user:b is refused — and user:b's own count stays at zero.
        assertThatThrownBy(() -> limiter.acquire("user:b", "ip:shared")).isInstanceOf(InviteRateLimitedException.class);
        for (int i = 0; i < 10; i++) {
            limiter.acquire("user:b", "ip:other");
        }
        assertThatThrownBy(() -> limiter.acquire("user:b", "ip:third")).isInstanceOf(InviteRateLimitedException.class);
    }
}
