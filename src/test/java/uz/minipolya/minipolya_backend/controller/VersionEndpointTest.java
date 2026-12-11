package uz.minipolya.minipolya_backend.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import uz.minipolya.minipolya_backend.support.DatabaseTest;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /api/version}: public, in the usual envelope, exactly {@code commit}, {@code built}
 * and {@code env} — what the auto-update script compares against the image it just started,
 * and what the frontend shows. Nothing else, and never a secret.
 *
 * <p>Deliberately the plain {@link DatabaseTest} context (no extra properties): every distinct
 * context keeps its own connection pool, and the suite must stay inside PostgreSQL's default
 * 100 connections. The values themselves (GIT_SHA, BUILD_TIME, APP_ENV, the profile fallback)
 * are covered by {@code BuildInfoTest}.
 */
@DatabaseTest
class VersionEndpointTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void answersWithoutCredentials() throws Exception {
        // A test run has no GIT_SHA, no BUILD_TIME, no APP_ENV and no deployment profile.
        mvc.perform(get("/api/version"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.commit").value("unknown"))
                .andExpect(jsonPath("$.data.built").value("unknown"))
                .andExpect(jsonPath("$.data.env").value("local"));
    }

    @Test
    void saysNothingElse() throws Exception {
        mvc.perform(get("/api/version"))
                .andExpect(jsonPath("$.data.length()").value(3))
                // The test context's own secrets must never be part of it.
                .andExpect(content().string(not(containsString("test-secret"))))
                .andExpect(content().string(not(containsString("test-bot-token"))))
                .andExpect(content().string(not(containsString("webhook"))));
    }
}
