package uz.minipolya.minipolya_backend.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * Which build this process is, for {@code GET /api/version} and the startup log.
 *
 * <ul>
 *   <li>{@code commit} — the full git SHA the image was built from ({@code GIT_SHA}, a Docker
 *       build argument the CI passes; the Dockerfile turns it into an environment variable).
 *       {@code deploy/auto-update.sh} compares it with the image's
 *       {@code org.opencontainers.image.revision} label to know the new image is the one
 *       answering.</li>
 *   <li>{@code built} — when the image was built, ISO-8601 UTC ({@code BUILD_TIME}).</li>
 *   <li>{@code env} — {@code APP_ENV} (staging | prod) from the server's compose file, or,
 *       when that is not set, the deployment profile that is active; {@code local} for none.</li>
 * </ul>
 *
 * <p>Public by design and therefore free of anything secret: three short strings the frontend
 * shows in its "about" line.
 */
@Slf4j
@Component
public class BuildInfo {

    static final String UNKNOWN = "unknown";

    private final String commit;
    private final String built;
    private final String env;

    public BuildInfo(AppProperties properties, Environment environment) {
        AppProperties.Build build = properties.getBuild();
        this.commit = orUnknown(build.getCommit());
        this.built = orUnknown(build.getTime());
        this.env = hasText(build.getEnv()) ? build.getEnv().trim() : fromProfiles(environment.getActiveProfiles());
    }

    public String commit() {
        return commit;
    }

    public String built() {
        return built;
    }

    public String env() {
        return env;
    }

    /** One line, so "what is running" can be read from {@code docker compose logs backend}. */
    @EventListener(ApplicationReadyEvent.class)
    public void logVersion() {
        log.info("[version] commit={} built={} env={}", commit, built, env);
    }

    static String fromProfiles(String[] activeProfiles) {
        List<String> profiles = Arrays.asList(activeProfiles);
        if (profiles.contains("prod")) {
            return "prod";
        }
        if (profiles.contains("staging")) {
            return "staging";
        }
        if (profiles.contains("dev")) {
            return "dev";
        }
        return "local";
    }

    private static String orUnknown(String value) {
        return hasText(value) ? value.trim() : UNKNOWN;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
