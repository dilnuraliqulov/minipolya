package uz.minipolya.minipolya_backend.telegram;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * Polling mode, for a bot with no public webhook URL — a developer's machine ({@code dev}) or
 * the staging test server ({@code staging}): deletes the webhook, then loops on getUpdates and
 * hands each update to {@link TelegramUpdateHandler}, the same handler the webhook uses.
 *
 * <p>Exists only under {@code dev} or {@code staging} with TELEGRAM_BOT_MODE=polling.
 * {@link TelegramBotModeGuard} refuses polling under any other profile (so never under
 * {@code prod}), and {@link TelegramReceiveMode} refuses to start when the mode is polling but
 * this bean was not created — a bot that silently receives nothing.
 *
 * <p>A failed getUpdates is logged at WARN and retried with a doubling pause (1 s up to 60 s,
 * back to 1 s after a success). A 409 Conflict (a webhook was set again, or another process
 * polls the same bot) deletes the webhook again before the retry. Only the method, the error
 * code and Telegram's description are logged: the token lives in the URL, which
 * {@link TelegramApi} never lets into an exception message.
 */
@Slf4j
@Component
@Profile("dev | staging")
@ConditionalOnProperty(name = "app.bot.mode", havingValue = "polling")
@RequiredArgsConstructor
public class TelegramPolling {

    static final int POLL_TIMEOUT_SECONDS = 25;
    static final long FIRST_PAUSE_MS = 1_000;
    static final long MAX_PAUSE_MS = 60_000;

    private final TelegramApi api;
    private final TelegramUpdateHandler handler;

    private volatile boolean running;
    private Thread worker;

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (running) {
            return;
        }
        if (!api.isActive()) {
            log.warn("[telegram] mode=polling, but the bot is not active (no BOT_TOKEN or app.bot.enabled=false): "
                    + "not polling");
            return;
        }
        running = true;
        worker = Thread.ofPlatform().daemon().name("telegram-polling").start(this::loop);
        log.info("[telegram] mode=polling, poller started");
    }

    @PreDestroy
    public synchronized void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }

    /** True from {@link #start()} until {@link #stop()} (or an interrupt) ends the loop. */
    public boolean isRunning() {
        return running;
    }

    /** The pause after the {@code failures}-th failure in a row: 1 s, 2 s, 4 s … capped at 60 s. */
    static long pauseMs(int failures) {
        int doublings = Math.min(Math.max(failures, 1) - 1, 16);
        return Math.min(MAX_PAUSE_MS, FIRST_PAUSE_MS << doublings);
    }

    private void loop() {
        deleteWebhook();
        long offset = 0;
        int failures = 0;
        while (running) {
            try {
                JsonNode updates = api.call("getUpdates", Map.of(
                        "offset", offset,
                        "timeout", POLL_TIMEOUT_SECONDS,
                        "allowed_updates", List.of("message", "callback_query")));
                if (failures > 0) {
                    log.info("[telegram] getUpdates works again after {} failure(s)", failures);
                    failures = 0;
                }
                for (JsonNode update : updates) {
                    offset = Math.max(offset, update.path("update_id").asLong() + 1);
                    handler.handle(update);
                }
            } catch (TelegramApiException ex) {
                if (!running) {
                    return;
                }
                failures++;
                long pause = pauseMs(failures);
                if (ex.getErrorCode() == 409) {
                    log.warn("[telegram] getUpdates: 409 Conflict — a webhook is set or another process polls "
                            + "this bot; deleting the webhook, retrying in {} ms (failure {})", pause, failures);
                    pause(pause);
                    deleteWebhook();
                } else {
                    // errorCode 0: Telegram unreachable (network); otherwise Telegram's own refusal.
                    log.warn("[telegram] getUpdates: {}; retrying in {} ms (failure {})", ex.getMessage(), pause, failures);
                    pause(pause);
                }
            } catch (RuntimeException ex) {
                if (!running) {
                    return;
                }
                failures++;
                long pause = pauseMs(failures);
                log.warn("[telegram] polling loop: {}; retrying in {} ms (failure {})",
                        ex.getClass().getName(), pause, failures);
                pause(pause);
            }
        }
    }

    private void deleteWebhook() {
        if (!running) {
            return;
        }
        try {
            api.call("deleteWebhook", Map.of("drop_pending_updates", false));
            log.info("[telegram] webhook deleted, polling getUpdates");
        } catch (TelegramApiException ex) {
            log.warn("[telegram] deleteWebhook: {}", ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("[telegram] deleteWebhook: {}", ex.getClass().getName());
        }
    }

    private void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
