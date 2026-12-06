package uz.minipolya.minipolya_backend.telegram;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import uz.minipolya.minipolya_backend.config.AppProperties;

import java.net.URI;
import java.util.Map;

/**
 * Makes sure the way the bot receives updates is the one TELEGRAM_BOT_MODE asks for, and
 * says which at startup.
 *
 * <ul>
 *   <li>Once every bean exists, refuses to start when the mode is polling but no
 *       {@link TelegramPolling} was created (the bot would send but never receive — silently),
 *       or when the mode is webhook but a poller exists (it would delete the webhook).</li>
 *   <li>When the application is ready in webhook mode, logs
 *       {@code [telegram] mode=webhook, webhook url host=…} from getWebhookInfo (only the host:
 *       nothing else of the URL). Polling mode is logged by {@link TelegramPolling} itself.</li>
 * </ul>
 * Which profiles may poll at all is {@link TelegramBotModeGuard}'s rule.
 */
@Slf4j
@Component
public class TelegramReceiveMode implements SmartInitializingSingleton {

    private final AppProperties.Bot bot;
    private final ObjectProvider<TelegramPolling> poller;
    private final TelegramApi api;

    public TelegramReceiveMode(AppProperties appProperties, ObjectProvider<TelegramPolling> poller, TelegramApi api) {
        this.bot = appProperties.getBot();
        this.poller = poller;
        this.api = api;
    }

    @Override
    public void afterSingletonsInstantiated() {
        boolean hasPoller = poller.getIfAvailable() != null;
        if (bot.isPolling() && !hasPoller) {
            throw new IllegalStateException("TELEGRAM_BOT_MODE=polling, but no poller was created "
                    + "(TelegramPolling needs the dev or staging profile and app.bot.mode=polling): "
                    + "refusing to run a bot that receives nothing");
        }
        if (!bot.isPolling() && hasPoller) {
            throw new IllegalStateException("TELEGRAM_BOT_MODE=webhook, but a poller was created: "
                    + "it would delete the webhook");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (bot.isPolling()) {
            return; // TelegramPolling logs "mode=polling, poller started" (or why it did not)
        }
        if (!api.isActive()) {
            log.info("[telegram] mode=webhook, bot not active (no BOT_TOKEN or app.bot.enabled=false)");
            return;
        }
        Thread.ofVirtual().name("telegram-webhook-info").start(this::logWebhook);
    }

    void logWebhook() {
        try {
            String url = api.call("getWebhookInfo", Map.of()).path("url").asString("");
            if (url.isBlank()) {
                log.warn("[telegram] mode=webhook, but no webhook is set at Telegram: "
                        + "the bot receives nothing until setWebhook is called");
            } else {
                log.info("[telegram] mode=webhook, webhook url host={}", host(url));
            }
        } catch (TelegramApiException ex) {
            log.warn("[telegram] mode=webhook; getWebhookInfo: {}", ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("[telegram] mode=webhook; getWebhookInfo: {}", ex.getClass().getName());
        }
    }

    static String host(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "(unreadable)" : host;
        } catch (IllegalArgumentException ex) {
            return "(unreadable)";
        }
    }
}
