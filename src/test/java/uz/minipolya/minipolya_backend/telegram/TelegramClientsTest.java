package uz.minipolya.minipolya_backend.telegram;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** The Mini App's X-Telegram-Client header: kept per Telegram user for a day, only if it looks right. */
class TelegramClientsTest {

    @Test
    void remembersTheLastClientOfEachUser() {
        TelegramClients clients = new TelegramClients(Clock.systemUTC());
        clients.remember(1L, "ios 8.0");
        clients.remember(1L, "android 7.10");

        assertThat(clients.lastClient(1L)).isEqualTo("android 7.10");
        assertThat(clients.lastClient(2L)).isEqualTo("unknown");
        assertThat(clients.lastClient(null)).isEqualTo("unknown");
    }

    @Test
    void anythingButAPlatformAndAVersionIsUnknownAndNotKept() {
        TelegramClients clients = new TelegramClients(Clock.systemUTC());
        clients.remember(1L, "ios\n8.0 [phone] user=x phone confirmed");
        clients.remember(2L, "");

        assertThat(clients.lastClient(1L)).isEqualTo("unknown");
        assertThat(clients.lastClient(2L)).isEqualTo("unknown");
        assertThat(TelegramClients.describe("weba 8.0")).isEqualTo("weba 8.0");
        assertThat(TelegramClients.describe("tdesktop")).isEqualTo("tdesktop");
        assertThat(TelegramClients.describe(null)).isEqualTo("unknown");
    }

    @Test
    void forgetsAfterADay() {
        Instant start = Instant.parse("2026-12-05T10:00:00Z");
        Clock[] now = {Clock.fixed(start, ZoneOffset.UTC)};
        TelegramClients clients = new TelegramClients(new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now[0].instant();
            }
        });
        clients.remember(1L, "ios 8.0");
        now[0] = Clock.fixed(start.plus(Duration.ofHours(25)), ZoneOffset.UTC);

        assertThat(clients.lastClient(1L)).isEqualTo("unknown");
    }
}
