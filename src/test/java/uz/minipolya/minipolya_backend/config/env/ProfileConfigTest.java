package uz.minipolya.minipolya_backend.config.env;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import uz.minipolya.minipolya_backend.config.AppProperties;
import uz.minipolya.minipolya_backend.config.CardTokenCipher;
import uz.minipolya.minipolya_backend.provider.atmos.AtmosEnvironmentGuard;
import uz.minipolya.minipolya_backend.provider.FakePaymentProvider;
import uz.minipolya.minipolya_backend.provider.fake.FakePaymentsView;
import uz.minipolya.minipolya_backend.provider.fake.FakeProviderStore;
import uz.minipolya.minipolya_backend.provider.fake.InMemoryFakeProviderStore;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.telegram.TelegramBotModeGuard;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * {@code application-prod.yaml} and {@code application-staging.yaml} as a real start-up reads
 * them (application.yaml, then the profile's file), and the startup guards against that real
 * configuration rather than a hand-built one.
 *
 * <p>Every value a test depends on is pinned with {@code withPropertyValues}, which outranks
 * the developer's {@code .env} that application.yaml imports: what a laptop happens to have
 * set must not decide these.
 */
class ProfileConfigTest {

    /** The only setting allowed to differ between staging and prod (CLAUDE.md, "Profiles"). */
    private static final Set<String> STAGING_MAY_DIFFER = Set.of("app.bot.mode");

    private final ApplicationContextRunner config = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Configuration
    @EnableConfigurationProperties(AppProperties.class)
    static class Properties {
    }

    private final ApplicationContextRunner guards = config.withUserConfiguration(Properties.class);

    // ---------------------------------------------------------------------------------------
    // What application-prod.yaml says
    // ---------------------------------------------------------------------------------------

    @Test
    void prodTrustsCaddysForwardedHeadersAndShowsNoErrorDetail() {
        config.withPropertyValues("spring.profiles.active=prod,atmos").run(context -> {
            ConfigurableEnvironment env = context.getEnvironment();
            assertThat(env.getProperty("server.forward-headers-strategy")).isEqualTo("native");
            assertThat(env.getProperty("server.error.include-message")).isEqualTo("never");
            assertThat(env.getProperty("server.error.include-binding-errors")).isEqualTo("never");
            assertThat(env.getProperty("server.error.include-stacktrace")).isEqualTo("never");
            assertThat(env.getProperty("server.error.include-exception")).isEqualTo("false");
            assertThat(env.getProperty("logging.level.root")).isEqualTo("INFO");
        });
    }

    @Test
    void prodSizesItsPoolAgainstPostgresConnectionLimit() {
        config.withPropertyValues("spring.profiles.active=prod,atmos").run(context -> {
            ConfigurableEnvironment env = context.getEnvironment();
            // 20 of PostgreSQL's 97 non-superuser connections (max_connections=100): see the
            // reasoning in application-prod.yaml.
            assertThat(env.getProperty("spring.datasource.hikari.maximum-pool-size", Integer.class)).isEqualTo(20);
            assertThat(env.getProperty("spring.datasource.hikari.minimum-idle", Integer.class)).isEqualTo(5);
            assertThat(env.getProperty("spring.datasource.hikari.connection-timeout", Long.class)).isEqualTo(10_000L);
        });
    }

    @Test
    void prodIsAWebhookBotWhateverTelegramBotModeSays() {
        // TELEGRAM_BOT_MODE no longer comes from compose, and under prod it cannot pick
        // polling by accident: application-prod.yaml states webhook.
        config.withPropertyValues("spring.profiles.active=prod,atmos", "TELEGRAM_BOT_MODE=polling")
                .run(context -> assertThat(context.getEnvironment().getProperty("app.bot.mode")).isEqualTo("webhook"));
    }

    @Test
    void stagingPollsByDefault() {
        config.withPropertyValues("spring.profiles.active=staging,atmos").run(context ->
                assertThat(context.getEnvironment().getProperty("app.bot.mode")).isEqualTo("polling"));
    }

    @Test
    void openInViewIsStatedOnForEveryProfile() {
        // GameService.joinGame relies on it (see application.yaml); it must be a decision,
        // not a default that a Spring upgrade could flip.
        for (String profiles : new String[] {"", "dev", "staging,atmos", "prod,atmos"}) {
            config.withPropertyValues("spring.profiles.active=" + profiles).run(context ->
                    assertThat(context.getEnvironment().getProperty("spring.jpa.open-in-view")).isEqualTo("true"));
        }
    }

    @Test
    void localRunsAndTestsKeepTheSmallPool() {
        config.run(context -> assertThat(context.getEnvironment()
                .getProperty("spring.datasource.hikari.maximum-pool-size", Integer.class)).isEqualTo(10));
    }

    // ---------------------------------------------------------------------------------------
    // Staging differs from prod only where it is documented to
    // ---------------------------------------------------------------------------------------

    @Test
    void stagingAndProdResolveEverySettingTheSameExceptTheBotMode() {
        Map<String, String> prod = profileSettings("prod,atmos", "application-prod.yaml");
        Map<String, String> staging = profileSettings("staging,atmos", "application-staging.yaml");

        Set<String> keys = new TreeSet<>(prod.keySet());
        keys.addAll(staging.keySet());
        Map<String, String> differences = new TreeMap<>();
        for (String key : keys) {
            String inProd = resolved("prod,atmos", key);
            String inStaging = resolved("staging,atmos", key);
            if (!Objects.equals(inProd, inStaging)) {
                differences.put(key, "staging=" + inStaging + " prod=" + inProd);
            }
        }
        assertThat(differences.keySet())
                .as("staging may differ from prod only in %s (CLAUDE.md, \"Profiles\"); found %s",
                        STAGING_MAY_DIFFER, differences)
                .isEqualTo(STAGING_MAY_DIFFER);
    }

    /** The keys a profile's own file defines. */
    private Map<String, String> profileSettings(String profiles, String file) {
        AtomicReference<Map<String, String>> keys = new AtomicReference<>(new TreeMap<>());
        config.withPropertyValues("spring.profiles.active=" + profiles).run(context -> {
            for (PropertySource<?> source : context.getEnvironment().getPropertySources()) {
                if (source.getName().contains(file) && source instanceof EnumerablePropertySource<?> e) {
                    for (String name : e.getPropertyNames()) {
                        keys.get().put(name, String.valueOf(e.getProperty(name)));
                    }
                }
            }
        });
        assertThat(keys.get()).as("%s was not loaded for %s", file, profiles).isNotEmpty();
        return keys.get();
    }

    private String resolved(String profiles, String key) {
        AtomicReference<String> value = new AtomicReference<>();
        config.withPropertyValues("spring.profiles.active=" + profiles, "TELEGRAM_BOT_MODE=")
                .run(context -> value.set(context.getEnvironment().getProperty(key)));
        return value.get();
    }

    // ---------------------------------------------------------------------------------------
    // The startup guards, against the real prod configuration
    // ---------------------------------------------------------------------------------------

    @Test
    void prodRefusesPolling() {
        // The only way left to ask for polling under prod is app.bot.mode itself
        // (APP_BOT_MODE), which outranks the profile's file — and the guard refuses it.
        guards.withUserConfiguration(TelegramBotModeGuard.class)
                .withPropertyValues("spring.profiles.active=prod,atmos", "app.bot.mode=polling")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("TELEGRAM_BOT_MODE=polling is for development"));
    }

    @Test
    void prodRefusesTheFakePaymentProvider() {
        guards.withBean(Clock.class, Clock::systemUTC)
                .withBean(FakeProviderStore.class, InMemoryFakeProviderStore::new)
                .withBean(UserRepository.class, () -> mock(UserRepository.class))
                .withUserConfiguration(FakePaymentProvider.class, FakePaymentsView.class)
                // prod alone, as if `atmos` were forgotten: application.yaml's default
                // provider is fake, and it must refuse rather than take payments.
                .withPropertyValues("spring.profiles.active=prod", "PAYMENTS_PROVIDER=fake")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("must never run under the prod or atmos profile"));
    }

    @Test
    void prodRefusesTheAtmosSandboxAndAnUnsetEnvironment() {
        ApplicationContextRunner atmos = guards.withUserConfiguration(AtmosEnvironmentGuard.class);
        atmos.withPropertyValues("spring.profiles.active=prod,atmos", "ATMOS_ENVIRONMENT=sandbox")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("ATMOS_ENVIRONMENT=production"));
        atmos.withPropertyValues("spring.profiles.active=prod,atmos", "ATMOS_ENVIRONMENT=")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("ATMOS_ENVIRONMENT=production"));
        atmos.withPropertyValues("spring.profiles.active=prod,atmos", "ATMOS_ENVIRONMENT=production")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void prodRefusesAMissingCardTokenKey() {
        guards.withUserConfiguration(CardTokenCipher.class)
                .withPropertyValues("spring.profiles.active=prod,atmos", "CARD_TOKEN_KEY=")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("CARD_TOKEN_KEY is not set"));
    }
}
