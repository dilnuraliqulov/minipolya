package uz.minipolya.minipolya_backend.controller;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uz.minipolya.minipolya_backend.audit.AuditAction;
import uz.minipolya.minipolya_backend.audit.AuditEntityType;
import uz.minipolya.minipolya_backend.entity.Notification;
import uz.minipolya.minipolya_backend.entity.Team;
import uz.minipolya.minipolya_backend.entity.TeamLevel;
import uz.minipolya.minipolya_backend.entity.TeamMember;
import uz.minipolya.minipolya_backend.entity.User;
import uz.minipolya.minipolya_backend.repository.AuditLogRepository;
import uz.minipolya.minipolya_backend.repository.TeamRepository;
import uz.minipolya.minipolya_backend.repository.UserRepository;
import uz.minipolya.minipolya_backend.service.InviteRateLimiter;
import uz.minipolya.minipolya_backend.support.DatabaseTest;
import uz.minipolya.minipolya_backend.support.TestData;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Team invite links: the preview, joining (no phone needed), every coded error, renewing,
 * members sharing, the rate limit, the audit entries and the leader's notification.
 */
@DatabaseTest
@ExtendWith(OutputCaptureExtension.class)
class TeamInviteLinkTest {

    private static final AtomicInteger IPS = new AtomicInteger(1);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private TestData data;
    @Autowired
    private TeamRepository teams;
    @Autowired
    private UserRepository users;
    @Autowired
    private AuditLogRepository auditLog;
    /** notify() runs in a transaction of its own, which cannot see this test's rows: checked as a call. */
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private uz.minipolya.minipolya_backend.service.NotificationService notificationService;
    @Autowired
    private InviteRateLimiter limiter;

    private User leader;
    private Team team;
    /** A fresh address for each test, so the per-address limit is the test's own. */
    private String ip;

    @BeforeEach
    void setUp() {
        limiter.reset();
        ip = "10.20." + (IPS.get() / 250) + "." + (IPS.getAndIncrement() % 250 + 1);
        leader = data.user("Sardor Karimov");
        leader.setFirstName("Sardor");
        leader.setLanguage("uz");
        users.saveAndFlush(leader);
        team = data.team(leader, "Chilonzor Lions");
        team.setLevel(TeamLevel.ORTA);
        team.addMember(TeamMember.builder().user(leader).role("leader").build());
        team = teams.saveAndFlush(team);
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, User user) {
        return request.header("Authorization", data.bearer(user)).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        });
    }

    private String code() throws Exception {
        String body = mvc.perform(as(get("/api/teams/" + team.getId() + "/invite"), leader))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data.code");
    }

    private ResultActions preview(String code, User user) throws Exception {
        return mvc.perform(as(get("/api/teams/invite/" + code), user));
    }

    private ResultActions join(String code, User user) throws Exception {
        return mvc.perform(as(post("/api/teams/invite/" + code + "/join"), user));
    }

    @Test
    void theCodeFitsATelegramStartParameterAndIsUnguessable() throws Exception {
        String code = code();
        assertThat(code).matches("[A-Za-z0-9_-]{22}");
        assertThat(("team_" + code).length()).isLessThanOrEqualTo(64);
    }

    @Test
    void thePreviewShowsOnlyPublicTeamInfoWithTheLeadersFirstName() throws Exception {
        User friend = data.userWithoutPhone("Aziz");
        String json = preview(code(), friend)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.team.name").value("Chilonzor Lions"))
                .andExpect(jsonPath("$.data.team.level").value("orta"))
                .andExpect(jsonPath("$.data.team.memberCount").value(1))
                .andExpect(jsonPath("$.data.leaderFirstName").value("Sardor"))
                .andExpect(jsonPath("$.data.isMember").value(false))
                .andExpect(jsonPath("$.data.isLeader").value(false))
                .andReturn().getResponse().getContentAsString();
        assertThat(json).doesNotContain("phone").doesNotContain(leader.getPhone());
    }

    @Test
    void theLeaderOpeningTheirOwnLinkIsToldTheyLeadIt() throws Exception {
        preview(code(), leader)
                .andExpect(jsonPath("$.data.isLeader").value(true))
                .andExpect(jsonPath("$.data.isMember").value(true));
    }

    @Test
    void joiningNeedsNoPhoneIsAuditedAndTellsTheLeader() throws Exception {
        User friend = data.userWithoutPhone("Aziz Rahimov");
        friend.setFirstName("Aziz");
        users.saveAndFlush(friend);

        join(code(), friend)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Joined team"))
                .andExpect(jsonPath("$.data.members.length()").value(2));

        assertThat(auditLog.findFirstByEntityTypeAndEntityIdAndActionOrderByCreatedAtDescIdDesc(
                AuditEntityType.TEAM, team.getId(), AuditAction.TEAM_JOINED_BY_INVITE.name())).isPresent();
        org.mockito.Mockito.verify(notificationService).notify(leader.getId(),
                Notification.Type.TEAM_MEMBER_JOINED, "⚽ «Chilonzor Lions» jamoasi", "Aziz jamoangizga qoʻshildi",
                Notification.ReferenceType.TEAM, team.getId());
    }

    @Test
    void anUnknownCodeIsInviteInvalidAndIsLoggedWithoutTheCode(CapturedOutput output) throws Exception {
        User friend = data.user("Aziz");
        preview("NoSuchCode1234567890ab", friend)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVITE_INVALID"));
        join("NoSuchCode1234567890ab", friend)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVITE_INVALID"));
        assertThat(output.getAll()).contains("[invite] unknown or renewed code").doesNotContain("NoSuchCode");
    }

    @Test
    void joiningTwiceIsAlreadyMember() throws Exception {
        User friend = data.user("Aziz");
        String code = code();
        join(code, friend).andExpect(status().isOk());
        join(code, friend)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));
    }

    @Test
    void regeneratingKillsTheOldCodeAtOnceAndIsAudited() throws Exception {
        String old = code();
        String body = mvc.perform(as(post("/api/teams/" + team.getId() + "/invite/regenerate"), leader))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String fresh = JsonPath.read(body, "$.data.code");
        assertThat(fresh).isNotEqualTo(old);

        User friend = data.user("Aziz");
        join(old, friend).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("INVITE_INVALID"));
        join(fresh, friend).andExpect(status().isOk());
        assertThat(auditLog.findFirstByEntityTypeAndEntityIdAndActionOrderByCreatedAtDescIdDesc(
                AuditEntityType.TEAM, team.getId(), AuditAction.TEAM_INVITE_REGENERATED.name()))
                .get().extracting(e -> e.getChanges()).asString().doesNotContain(old).doesNotContain(fresh);
    }

    @Test
    void onlyTheLeaderRegeneratesEvenWhenMembersMayShare() throws Exception {
        User member = data.user("Bobur");
        join(code(), member).andExpect(status().isOk());

        // Sharing off (the default): a member gets no link at all.
        mvc.perform(as(get("/api/teams/" + team.getId() + "/invite"), member)).andExpect(status().isForbidden());

        mvc.perform(as(patch("/api/teams/" + team.getId()), leader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"membersCanInvite\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.membersCanInvite").value(true));
        assertThat(auditLog.findFirstByEntityTypeAndEntityIdAndActionOrderByCreatedAtDescIdDesc(
                AuditEntityType.TEAM, team.getId(), AuditAction.TEAM_INVITE_SHARING_CHANGED.name())).isPresent();

        // Now the member sees and shares the same link, but cannot renew it.
        mvc.perform(as(get("/api/teams/" + team.getId() + "/invite"), member)).andExpect(status().isOk());
        mvc.perform(as(post("/api/teams/" + team.getId() + "/invite/regenerate"), member))
                .andExpect(status().isForbidden());
        // Nor can a member change the setting.
        mvc.perform(as(patch("/api/teams/" + team.getId()), member)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"membersCanInvite\":false}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anEmptyTeamUpdateIsStillABadRequest() throws Exception {
        mvc.perform(as(patch("/api/teams/" + team.getId()), leader)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void tenAttemptsAMinutePerUserThenTooManyAttemptsLoggedWithoutTheCode(CapturedOutput output) throws Exception {
        User guesser = data.user("Guesser");
        for (int i = 0; i < 10; i++) {
            preview("Guess" + i + "xxxxxxxxxxxxxxxx", guesser).andExpect(status().isNotFound());
        }
        preview("Guess10xxxxxxxxxxxxxxx", guesser)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_ATTEMPTS"));
        // A real code does not get through either.
        join(code(), guesser).andExpect(status().isTooManyRequests());
        assertThat(output.getAll()).contains("[invite] refused: too many attempts").doesNotContain("Guess10");
    }

    @Test
    void theLimitIsPerAddressTooAcrossUsers() throws Exception {
        for (int i = 0; i < 10; i++) {
            preview("Guess" + i + "xxxxxxxxxxxxxxxx", data.user("Sock puppet " + i)).andExpect(status().isNotFound());
        }
        preview(code(), data.user("Another")).andExpect(status().isTooManyRequests());
    }
}
