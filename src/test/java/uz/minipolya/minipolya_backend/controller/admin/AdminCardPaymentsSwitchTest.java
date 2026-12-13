package uz.minipolya.minipolya_backend.controller.admin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import uz.minipolya.minipolya_backend.entity.Stadium;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The card-payment kill switch: changeset 066 (column, default off), the admin endpoints that
 * read and turn it (admin only, audited as SETTINGS_CHANGED), the public {@code GET /api/config}
 * the Mini App reads, and the owner's payout readiness in the admin stadium views.
 */
@DatabaseTest
class AdminCardPaymentsSwitchTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private TestData data;
    @Autowired
    private JdbcTemplate jdbc;

    private String adminToken;

    @BeforeEach
    void setUp() {
        User admin = data.admin("Switch Admin");
        adminToken = data.bearer(admin);
        // The settings row is shared by the whole suite: start every test from a known state
        // rather than from whatever an earlier class left. Rolled back with the test.
        data.cardPaymentsOff();
    }

    // ---- the migration ----

    @Test
    void theColumnIsNotNullAndOffByDefault() {
        Map<String, Object> column = jdbc.queryForMap("""
                SELECT is_nullable, column_default, data_type FROM information_schema.columns
                WHERE table_name = 'platform_settings' AND column_name = 'card_payments_enabled'""");
        assertThat(column.get("data_type")).isEqualTo("boolean");
        assertThat(column.get("is_nullable")).isEqualTo("NO");
        assertThat(String.valueOf(column.get("column_default"))).isEqualTo("false");
        // The migration's default, not the shared row's current value: a row written without
        // the column gets false. (Delete + insert, rolled back with the test; every other
        // column of the table has a default too.)
        jdbc.update("DELETE FROM platform_settings");
        assertThat(jdbc.queryForObject(
                "INSERT INTO platform_settings DEFAULT VALUES RETURNING card_payments_enabled", Boolean.class))
                .isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM databasechangelog WHERE id = '066-card-payments-enabled'", Integer.class))
                .isEqualTo(1);
    }

    // ---- the public config ----

    @Test
    void thePublicConfigNeedsNoSignInAndFollowsTheSwitch() throws Exception {
        mvc.perform(get("/api/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.cardPaymentsEnabled").value(false));

        data.cardPaymentsOn();

        mvc.perform(get("/api/config"))
                .andExpect(jsonPath("$.data.cardPaymentsEnabled").value(true));
    }

    // ---- the admin endpoints ----

    @Test
    void anAdminTurnsItOnAndOffAndEachChangeIsAuditedOnce() throws Exception {
        mvc.perform(get("/api/admin/settings/card-payments").header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cardPaymentsEnabled").value(false));

        turn(true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Card payments enabled"))
                .andExpect(jsonPath("$.data.cardPaymentsEnabled").value(true));
        // Unchanged: nothing written, nothing audited.
        turn(true).andExpect(status().isOk());
        mvc.perform(get("/api/admin/settings").header("Authorization", adminToken))
                .andExpect(jsonPath("$.data.cardPaymentsEnabled").value(true));
        turn(false)
                .andExpect(jsonPath("$.message").value("Card payments disabled"))
                .andExpect(jsonPath("$.data.cardPaymentsEnabled").value(false));

        mvc.perform(get("/api/admin/audit-log").header("Authorization", adminToken)
                        .param("action", "SETTINGS_CHANGED"))
                .andExpect(jsonPath("$.data.content", hasSize(2)))
                .andExpect(jsonPath("$.data.content[0].entity.type").value("platform_settings"))
                .andExpect(jsonPath("$.data.content[0].changes[?(@.field=='cardPaymentsEnabled')].newValue",
                        hasItem(anyOf(is(false), is("false")))))
                .andExpect(jsonPath("$.data.content[1].changes[?(@.field=='cardPaymentsEnabled')].newValue",
                        hasItem(anyOf(is(true), is("true")))));
    }

    @Test
    void theGeneralSettingsUpdateTurnsItToo() throws Exception {
        mvc.perform(put("/api/admin/settings").header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cardPaymentsEnabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cardPaymentsEnabled").value(true));
    }

    @Test
    void nobodyButAnAdminMayReadOrTurnIt() throws Exception {
        String player = data.bearer(data.user("Switch Player"));
        String owner = data.bearer(data.owner("Switch Owner"));
        for (String token : new String[]{player, owner}) {
            mvc.perform(get("/api/admin/settings/card-payments").header("Authorization", token))
                    .andExpect(status().isForbidden());
            mvc.perform(put("/api/admin/settings/card-payments").header("Authorization", token)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(put("/api/admin/settings/card-payments")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT card_payments_enabled FROM platform_settings", Boolean.class))
                .isFalse();
    }

    @Test
    void aMissingValueIsA400() throws Exception {
        mvc.perform(put("/api/admin/settings/card-payments").header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    // ---- the owner's readiness in the admin views ----

    @Test
    void theAdminStadiumViewsShowWhetherTheOwnerCanBePaid() throws Exception {
        User owner = data.owner("Ready Owner");
        Stadium stadium = data.stadium(owner, "Ready Arena");

        mvc.perform(get("/api/admin/stadiums/" + stadium.getId()).header("Authorization", adminToken))
                .andExpect(jsonPath("$.data.ownerPayoutReady").value(false));

        data.payoutReady(owner);

        mvc.perform(get("/api/admin/stadiums/" + stadium.getId()).header("Authorization", adminToken))
                .andExpect(jsonPath("$.data.ownerContractStatus").value("signed"))
                .andExpect(jsonPath("$.data.ownerPayoutReady").value(true));
        mvc.perform(get("/api/admin/stadiums").header("Authorization", adminToken)
                        .param("ownerId", owner.getId().toString()))
                .andExpect(jsonPath("$.data.content[0].ownerPayoutReady").value(true));
        mvc.perform(get("/api/admin/users/" + owner.getId() + "/legal-details").header("Authorization", adminToken))
                .andExpect(jsonPath("$.data.payoutReady").value(true));
    }

    private org.springframework.test.web.servlet.ResultActions turn(boolean enabled) throws Exception {
        return mvc.perform(put("/api/admin/settings/card-payments").header("Authorization", adminToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":" + enabled + "}"));
    }
}
