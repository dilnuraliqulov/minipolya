package uz.minipolya.minipolya_backend.repository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Changeset 059: after 058 marked every phone verified, only a phone whose last audited write
 * was the user's own Telegram contact stays verified. Runs the changeset's own UPDATE (read
 * from the file) inside the test's rolled-back transaction.
 */
@DatabaseTest
class PhoneVerifiedBackfillTest {

    private static final Path CHANGESET =
            Path.of("src/main/resources/db/changelog/changes/059-phone-verified-only-shared.sql");

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TestData data;
    @Autowired
    private UserRepository users;

    private void audit(User user, String action, String changes, Instant at) {
        users.flush();   // the rows TestData saved, written before the plain JDBC insert
        jdbc.update("""
                INSERT INTO audit_log (id, user_id, actor_type, action, entity_type, entity_id, changes, created_at)
                VALUES (?, ?, 'PLAYER', ?, 'user', ?, ?, ?)
                """, UUID.randomUUID(), user.getId(), action, user.getId(), changes, Timestamp.from(at));
    }

    private boolean verified(User user) {
        return jdbc.queryForObject("SELECT phone_verified_at IS NOT NULL FROM users WHERE id = ?",
                Boolean.class, user.getId());
    }

    private void runChangeset() throws Exception {
        users.flush();
        String sql = Files.readString(CHANGESET, StandardCharsets.UTF_8);
        String update = sql.substring(sql.indexOf("UPDATE users"));
        jdbc.update(update.trim().replaceAll(";\\s*$", ""));
    }

    @Test
    void onlyPhonesLastSharedThroughTelegramStayVerified() throws Exception {
        Instant t = Instant.parse("2026-11-20T10:00:00Z");
        String phoneChanged = "[{\"field\":\"phoneChanged\",\"oldValue\":false,\"newValue\":true}]";

        User viaBot = data.user("Shared in the bot");
        audit(viaBot, "PHONE_SHARED_VIA_BOT", phoneChanged, t);

        User typed = data.user("Typed in the profile");
        audit(typed, "PROFILE_UPDATED", phoneChanged, t);

        User typedThenShared = data.user("Typed, then shared");
        audit(typedThenShared, "PROFILE_UPDATED", phoneChanged, t);
        audit(typedThenShared, "PHONE_SHARED_VIA_BOT", phoneChanged, t.plusSeconds(60));

        User sharedThenTyped = data.user("Shared, then typed another");
        audit(sharedThenTyped, "PHONE_SHARED_VIA_BOT", phoneChanged, t);
        audit(sharedThenTyped, "PROFILE_UPDATED", phoneChanged, t.plusSeconds(60));

        User sharedThenRenamed = data.user("Shared, then only renamed");
        audit(sharedThenRenamed, "PHONE_SHARED_VIA_BOT", phoneChanged, t);
        audit(sharedThenRenamed, "PROFILE_UPDATED",
                "[{\"field\":\"firstName\",\"oldValue\":null,\"newValue\":\"Ali\"}]", t.plusSeconds(60));

        User inMiniApp = data.user("Shared in the Mini App after 058");
        audit(inMiniApp, "PHONE_SHARED_IN_MINIAPP", phoneChanged, t);

        User noHistory = data.user("Seeded, no audit at all");

        runChangeset();

        assertThat(verified(viaBot)).isTrue();
        assertThat(verified(typed)).isFalse();
        assertThat(verified(typedThenShared)).isTrue();
        assertThat(verified(sharedThenTyped)).isFalse();
        assertThat(verified(sharedThenRenamed)).isTrue();
        assertThat(verified(inMiniApp)).isTrue();
        assertThat(verified(noHistory)).isFalse();
        // The phone itself is never touched.
        assertThat(jdbc.queryForObject("SELECT phone FROM users WHERE id = ?", String.class, typed.getId()))
                .isNotNull();
    }

    @Test
    void changeset060MarksALanguageAsChosenWhenItIsNotTheDefaultOrWasChangedOnRecord() throws Exception {
        User russian = data.user("Saved ru");
        users.flush();
        jdbc.update("UPDATE users SET language = 'ru', language_chosen_at = NULL WHERE id = ?", russian.getId());
        User switchedBackToUz = data.user("Changed, back to uz");
        audit(switchedBackToUz, "PROFILE_UPDATED",
                "[{\"field\":\"language\",\"oldValue\":\"ru\",\"newValue\":\"uz\"}]", Instant.now());
        User neverChose = data.user("Default uz, never chose");
        audit(neverChose, "PROFILE_UPDATED",
                "[{\"field\":\"firstName\",\"oldValue\":null,\"newValue\":\"Ali\"}]", Instant.now());
        users.flush();
        jdbc.update("UPDATE users SET language_chosen_at = NULL WHERE id IN (?, ?)",
                switchedBackToUz.getId(), neverChose.getId());

        String sql = Files.readString(
                Path.of("src/main/resources/db/changelog/changes/060-language-chosen-at.sql"), StandardCharsets.UTF_8);
        jdbc.update(sql.substring(sql.indexOf("UPDATE users")).trim().replaceAll(";\\s*$", ""));

        String chosen = "SELECT language_chosen_at IS NOT NULL FROM users WHERE id = ?";
        assertThat(jdbc.queryForObject(chosen, Boolean.class, russian.getId())).isTrue();
        assertThat(jdbc.queryForObject(chosen, Boolean.class, switchedBackToUz.getId())).isTrue();
        assertThat(jdbc.queryForObject(chosen, Boolean.class, neverChose.getId())).isFalse();
    }
}
