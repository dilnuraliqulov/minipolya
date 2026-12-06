package uz.minipolya.minipolya_backend.telegram;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import uz.minipolya.minipolya_backend.config.AppProperties;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Which profile and mode get a poller, end to end through the Spring context: the staging
 * server's bot used to receive nothing because the poller existed only under {@code dev}.
 */
@ExtendWith(OutputCaptureExtension.class)
class TelegramPollingStartupTest {

    private static final String TOKEN = "123456:SECRET-test-token";
    private static final String SECRET = "abcdefghijklmnopqrstuvwxyz_0123456789-ABC";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final TelegramApi api = mock(TelegramApi.class);
    private final TelegramUpdateHandler handler = mock(TelegramUpdateHandler.class);

    TelegramPollingStartupTest() {
        when(api.isActive()).thenReturn(true);
        when(api.call(anyString(), any())).thenAnswer(call -> switch ((String) call.getArgument(0)) {
            case "getUpdates" -> {
                nap();
                yield JSON.createArrayNode();
            }
            case "getWebhookInfo" -> JSON.readTree("{\"url\":\"https://hooks.example.uz/webhooks/telegram\"}");
            default -> JSON.readTree("true");
        });
    }

    /** A long poll that answers nothing; an interrupt (stop) ends it like a real HTTP call would. */
    private static void nap() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private ApplicationContextRunner runner(String mode, String... profiles) {
        AppProperties props = new AppProperties();
        props.getBot().setToken(TOKEN);
        props.getBot().setMode(mode);
        props.getBot().setWebhookSecret(SECRET);
        props.getBot().setMiniappUrl("https://app.minipolya.uz");
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles(profiles))
                .withPropertyValues("app.bot.mode=" + mode)
                .withBean(AppProperties.class, () -> props)
                .withBean(TelegramApi.class, () -> api)
                .withBean(TelegramUpdateHandler.class, () -> handler)
                .withUserConfiguration(TelegramBotModeGuard.class, TelegramReceiveMode.class);
    }

    private static void ready(ConfigurableApplicationContext context) {
        context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], context, Duration.ZERO));
    }

    @Test
    void stagingWithPollingHasAPollerThatStarts(CapturedOutput output) {
        runner("polling", "staging", "atmos").withUserConfiguration(TelegramPolling.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(TelegramPolling.class);

            ready(context.getSourceApplicationContext());

            assertThat(context.getBean(TelegramPolling.class).isRunning()).isTrue();
            verify(api, timeout(2_000)).call(eq("deleteWebhook"), any());
            verify(api, timeout(2_000).atLeast(1)).call(eq("getUpdates"), any());
            assertThat(output).contains("[telegram] mode=polling, poller started");
        });
        assertThat(output).doesNotContain(TOKEN);
    }

    @Test
    void devWithPollingHasAPoller() {
        runner("polling", "dev").withUserConfiguration(TelegramPolling.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(TelegramPolling.class);
        });
    }

    @Test
    void prodWithPollingRefusesToStart() {
        runner("polling", "prod", "atmos").withUserConfiguration(TelegramPolling.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("dev or staging profile");
        });
    }

    /** The regression itself: polling asked for, no poller created — the app must not start. */
    @Test
    void pollingWithoutAPollerRefusesToStart() {
        runner("polling", "staging").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasMessageContaining("TELEGRAM_BOT_MODE=polling, but no poller was created");
        });
    }

    @Test
    void webhookModeHasNoPollerAndLogsTheWebhookHost(CapturedOutput output) {
        for (String profile : new String[] {"prod", "staging", "dev"}) {
            runner("webhook", profile).withUserConfiguration(TelegramPolling.class).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(TelegramPolling.class);
                ready(context.getSourceApplicationContext());
            });
        }
        verify(api, timeout(2_000).atLeast(3)).call(eq("getWebhookInfo"), any());
        verify(api, never()).call(eq("getUpdates"), any());
        verify(api, never()).call(eq("deleteWebhook"), any());
        assertThat(output).contains("[telegram] mode=webhook, webhook url host=hooks.example.uz")
                .doesNotContain("/webhooks/telegram");
    }

    @Test
    void a409IsAWarningAndTheWebhookIsDeletedAgain(CapturedOutput output) {
        AtomicInteger polls = new AtomicInteger();
        when(api.call(eq("getUpdates"), any())).thenAnswer(call -> {
            if (polls.incrementAndGet() == 1) {
                throw new TelegramApiException("getUpdates", 409,
                        "Conflict: can't use getUpdates method while webhook is active");
            }
            nap();
            return JSON.createArrayNode();
        });
        TelegramPolling poller = new TelegramPolling(api, handler);
        try {
            poller.start();
            verify(api, timeout(5_000).times(2)).call(eq("deleteWebhook"), any());
            verify(api, timeout(5_000).atLeast(2)).call(eq("getUpdates"), any());
        } finally {
            poller.stop();
        }
        assertThat(output).contains("WARN").contains("getUpdates: 409 Conflict").doesNotContain(TOKEN);
    }

    @Test
    void networkFailuresBackOffWithoutTheToken(CapturedOutput output) {
        AtomicInteger polls = new AtomicInteger();
        when(api.call(eq("getUpdates"), any())).thenAnswer(call -> {
            if (polls.incrementAndGet() == 1) {
                throw new TelegramApiException("getUpdates", 0, "Telegram unreachable (ResourceAccessException)");
            }
            nap();
            return JSON.createArrayNode();
        });
        TelegramPolling poller = new TelegramPolling(api, handler);
        try {
            poller.start();
            verify(api, timeout(5_000).atLeast(2)).call(eq("getUpdates"), any());
        } finally {
            poller.stop();
        }
        assertThat(output).contains("getUpdates failed: 0 Telegram unreachable").contains("retrying in 1000 ms")
                .doesNotContain(TOKEN);
    }

    @Test
    void thePauseDoublesUpToAMinute() {
        assertThat(TelegramPolling.pauseMs(1)).isEqualTo(1_000);
        assertThat(TelegramPolling.pauseMs(2)).isEqualTo(2_000);
        assertThat(TelegramPolling.pauseMs(3)).isEqualTo(4_000);
        assertThat(TelegramPolling.pauseMs(7)).isEqualTo(60_000);
        assertThat(TelegramPolling.pauseMs(1_000)).isEqualTo(60_000);
    }

    @Test
    void anInactiveBotIsNotPolled(CapturedOutput output) {
        when(api.isActive()).thenReturn(false);
        TelegramPolling poller = new TelegramPolling(api, handler);
        poller.start();
        assertThat(poller.isRunning()).isFalse();
        verify(api, never()).call(anyString(), any());
        assertThat(output).contains("mode=polling, but the bot is not active");
    }
}
