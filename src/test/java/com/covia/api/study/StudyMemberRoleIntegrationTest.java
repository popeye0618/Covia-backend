package com.covia.api.study;

import com.covia.api.auth.dto.WithdrawalIn;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.service.WithdrawalTemplate;
import com.covia.api.global.error.BizException;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.service.StudyService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.study.lifecycle-enabled=true")
class StudyMemberRoleIntegrationTest {
    private static final String PASSWORD = "StudyMember123!";
    private static final String APPOINT = "{\"role\":\"OPERATOR\"}";
    private static final String DEMOTE = "{\"role\":\"MEMBER\"}";

    @Autowired WebApplicationContext context;
    @Autowired UserRegistration registration;
    @Autowired StudyService studies;
    @Autowired WithdrawalTemplate withdrawal;
    @Autowired PlatformTransactionManager transactions;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;
    private MockMvc mvc;
    private long leader;
    private long member;
    private long other;
    private long studyId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        String hash = passwords.encode(PASSWORD);
        member = register("스터디원", hash);
        leader = register("스터디장", hash);
        other = register("다른 회원", hash);
        studyId = createStudy(leader);
        joinFixture(studyId, member);
    }

    @AfterEach
    void clean() {
        for (long id : List.of(leader, member, other)) {
            jdbc.update("delete from studies where created_by_user_id=?", id);
        }
        for (long id : List.of(leader, member, other)) {
            jdbc.update("delete from withdrawal_session_cleanup where user_id=?", id);
            jdbc.update("delete from auth_identities where user_id=?", id);
            jdbc.update("delete from users where id=?", id);
        }
    }

    @Test
    void onlyCurrentLeaderCanChangeRolesAndOnlyInTheirStudy() throws Exception {
        long anotherStudy = createStudy(other);
        joinFixture(anotherStudy, member);
        change(other, member, APPOINT).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-001"));
        change(member, member, APPOINT).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-005"));
        change(leader, other, APPOINT).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-006"));

        joinFixture(studyId, other);
        change(leader, member, APPOINT).andExpect(status().isOk());
        change(member, other, APPOINT).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-005"));
        mvc.perform(patch("/api/studies/{id}/permissions", studyId).with(user(principal(member))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"permissions\":{\"CREATE_SESSION\":\"ALL_MEMBERS\"}}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("STUDY_ERR-005"));
        change(leader, other, APPOINT).andExpect(status().isOk());
        change(leader, other, DEMOTE).andExpect(status().isOk());
        assertThat(studies.detail(member, studyId).myRole()).isEqualTo(StudyRole.OPERATOR);
        assertThat(studies.detail(member, anotherStudy).myRole()).isEqualTo(StudyRole.MEMBER);

        jdbc.update("update studies set leader_user_id=? where id=?", other, studyId);
        change(leader, member, DEMOTE).andExpect(status().isForbidden());
        change(other, member, DEMOTE).andExpect(status().isOk());
    }

    @Test
    void rejectsInvalidRolesAndProtectsTheLeaderEvenOnRepeatedRequests() throws Exception {
        for (String body : List.of("{}", "null", "{\"role\":null}", "{\"role\":\"LEADER\"}",
                "{\"role\":0}", "{\"role\":1}", "{\"role\":\"1\"}", "{\"role\":\"operator\"}",
                "{\"role\":\"OTHER\"}", "{\"role\":\"OPERATOR\",\"userId\":1}",
                "{\"role\":\"MEMBER\",\"role\":\"OPERATOR\"}")) {
            change(leader, member, body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COM_ERR-001"));
        }
        for (String body : List.of(APPOINT, DEMOTE)) {
            change(leader, leader, body).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("STUDY_ERR-007"));
        }
        assertThat(studies.detail(member, studyId).myRole()).isEqualTo(StudyRole.MEMBER);
        assertThat(studies.detail(leader, studyId).myRole()).isEqualTo(StudyRole.LEADER);
    }

    @Test
    void checksLoginCsrfAndCallerAccessBeforeRevealingTheTarget() throws Exception {
        mvc.perform(roleRequest(member, APPOINT).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(roleRequest(member, APPOINT).with(user(principal(leader)))).andExpect(status().isForbidden());
        mvc.perform(roleRequest(member, APPOINT).with(user("guest").roles("GUEST")).with(csrf()))
                .andExpect(status().isForbidden());
        change(member, Long.MAX_VALUE, APPOINT).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-005"));
        jdbc.update("update users set status='SUSPENDED' where id=?", leader);
        change(leader, Long.MAX_VALUE, APPOINT).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-001"));
        jdbc.update("update users set status='ACTIVE' where id=?", leader);
        jdbc.update("update studies set deleted_at=now() where id=?", studyId);
        change(leader, member, APPOINT).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-001"));
    }

    @Test
    void requiresAnActiveAccountAndMembershipForTheTarget() throws Exception {
        for (String state : List.of("LEFT", "REMOVED")) {
            jdbc.update("update study_members set member_status=? where study_id=? and user_id=?", state, studyId, member);
            change(leader, member, APPOINT).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("STUDY_ERR-006"));
        }
        jdbc.update("update study_members set member_status='ACTIVE' where study_id=? and user_id=?", studyId, member);
        for (String state : List.of("DORMANT", "SUSPENDED", "WITHDRAWN")) {
            jdbc.update("update users set status=? where id=?", state, member);
            change(leader, member, APPOINT).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("STUDY_ERR-006"));
        }
        change(leader, Long.MAX_VALUE, APPOINT).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-006"));
        assertThat(jdbc.queryForObject("select member_role from study_members where study_id=? and user_id=?",
                String.class, studyId, member)).isEqualTo("MEMBER");
    }

    @Test
    void demotionQueuedBehindPromotionSeesItsCommittedRole() throws Exception {
        overlap(() -> setRole(StudyRole.OPERATOR), () -> setRole(StudyRole.MEMBER));
        assertThat(studies.detail(member, studyId).myRole()).isEqualTo(StudyRole.MEMBER);
    }

    @Test
    void queuedAppointmentUsesTheCurrentLeaderInTheLockedStudy() throws Exception {
        joinFixture(studyId, other);
        overlap(() -> jdbc.update("update studies set leader_user_id=? where id=?", other, studyId),
                () -> assertThatThrownBy(() -> setRole(StudyRole.OPERATOR))
                        .isInstanceOfSatisfying(BizException.class, ex ->
                                assertThat(ex.getErrorCode()).isEqualTo(StudyErrorCode.LEADER_REQUIRED)));
        assertThat(studies.detail(member, studyId).myRole()).isEqualTo(StudyRole.MEMBER);
    }

    @Test
    void withdrawalQueuedBehindPromotionEndsMembership() throws Exception {
        overlap(() -> setRole(StudyRole.OPERATOR), this::withdrawMember);
        assertThat(studies.list(member)).isEmpty();
        assertThat(jdbc.queryForObject("select member_status from study_members where study_id=? and user_id=?",
                String.class, studyId, member)).isEqualTo("LEFT");
    }

    @Test
    void promotionQueuedBehindWithdrawalRejectsTheInactiveTarget() throws Exception {
        overlap(this::withdrawMember, () -> assertThatThrownBy(() -> setRole(StudyRole.OPERATOR))
                .isInstanceOfSatisfying(BizException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND)));
        assertThat(studies.list(member)).isEmpty();
    }

    @Test
    void transferAndClosureRequireCurrentLeaderValidMemberAndViewedVersion() throws Exception {
        String path = "/api/studies/" + studyId;
        String toMember = "{\"newLeaderUserId\":" + member + ",\"expectedLeaderVersion\":0}";
        mvc.perform(patch(path + "/leader").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(toMember))
                .andExpect(status().isUnauthorized());
        mvc.perform(patch(path + "/leader").with(user(principal(leader))).contentType(MediaType.APPLICATION_JSON).content(toMember))
                .andExpect(status().isForbidden());
        for (String body : List.of("{}", "{\"newLeaderUserId\":1}", "{\"newLeaderUserId\":1,\"expectedLeaderVersion\":-1}",
                "{\"newLeaderUserId\":0,\"expectedLeaderVersion\":0}", "{\"newLeaderUserId\":1,\"expectedLeaderVersion\":null}")) {
            mvc.perform(patch(path + "/leader").with(user(principal(leader))).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        for (String body : List.of("{}", "{\"expectedLeaderVersion\":0.8}", "{\"expectedLeaderVersion\":\"0\"}",
                "{\"expectedLeaderVersion\":0,\"expectedLeaderVersion\":0}", "{\"expectedLeaderVersion\":0,\"other\":true}")) {
            mvc.perform(post(path + "/close").with(user(principal(leader))).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
        mvc.perform(delete(path + "/members/me").with(user(principal(leader))).with(csrf())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-011"));

        assertStudyError(() -> studies.transferLeadership(member, studyId, other, 0), StudyErrorCode.LEADER_REQUIRED);
        assertStudyError(() -> studies.close(other, studyId, 0), StudyErrorCode.STUDY_NOT_FOUND);
        assertStudyError(() -> studies.transferLeadership(leader, studyId, leader, 0), StudyErrorCode.SELF_TRANSFER);
        assertStudyError(() -> studies.transferLeadership(leader, studyId, other, 0), StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND);
        jdbc.update("update users set status='SUSPENDED' where id=?", member);
        assertStudyError(() -> studies.transferLeadership(leader, studyId, member, 0), StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND);
        jdbc.update("update users set status='ACTIVE' where id=?", member);

        studies.updateMemberRole(leader, studyId, member, StudyRole.OPERATOR);
        studies.transferLeadership(leader, studyId, member, 0);
        var former = studies.transferLeadership(member, studyId, leader, 1);
        assertThat(former.myRole()).isEqualTo(StudyRole.MEMBER);
        assertThat(former.leaderVersion()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select created_by_user_id from studies where id=?", Long.class, studyId)).isEqualTo(leader);
        assertStudyError(() -> studies.close(leader, studyId, 0), StudyErrorCode.LEADER_VERSION_CONFLICT);
        assertStudyError(() -> studies.transferLeadership(leader, studyId, other, 0), StudyErrorCode.LEADER_VERSION_CONFLICT);
    }

    @Test
    void closedStudyPreservesRecordsAndRefusesWritesEvenForTheLastLeader() throws Exception {
        var closed = studies.close(leader, studyId, 0);
        String path = "/api/studies/" + studyId;
        mvc.perform(patch(path).with(user(principal(leader))).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"변경\"}")).andExpect(status().isConflict());
        mvc.perform(patch(path + "/permissions").with(user(principal(leader))).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"permissions\":{\"CREATE_SESSION\":\"LEADER_ONLY\"}}")).andExpect(status().isConflict());
        change(leader, member, APPOINT).andExpect(status().isConflict());
        assertStudyError(() -> studies.transferLeadership(leader, studyId, member, 0), StudyErrorCode.STUDY_CLOSED);
        assertThat(studies.detail(member, studyId).allowedActions()).isEmpty();
        studies.leave(member, studyId);
        studies.leave(leader, studyId);
        assertStudyError(() -> studies.detail(member, studyId), StudyErrorCode.STUDY_NOT_FOUND);
        assertThat(jdbc.queryForObject("select closed_at from studies where id=? and deleted_at is null",
                java.time.LocalDateTime.class, studyId)).isEqualTo(closed.closedAt());
    }

    @Test
    void transferWinningTheAccountLockPreventsTheNewLeaderFromWithdrawing() throws Exception {
        overlap(() -> studies.transferLeadership(leader, studyId, member, 0),
                () -> assertStudyError(this::withdrawMember, StudyErrorCode.LEADER_CANNOT_WITHDRAW));
        assertThat(studies.detail(member, studyId).myRole()).isEqualTo(StudyRole.LEADER);
    }

    @Test
    void successorWhoAlreadyWithdrewCannotBecomeLeader() throws Exception {
        overlap(this::withdrawMember, () -> assertStudyError(
                () -> studies.transferLeadership(leader, studyId, member, 0), StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND));
        assertThat(studies.detail(leader, studyId).myRole()).isEqualTo(StudyRole.LEADER);
        assertThat(studies.detail(leader, studyId).leaderVersion()).isZero();
    }

    @Test
    void queuedTransferCannotReopenAClosedStudy() throws Exception {
        overlap(() -> studies.close(leader, studyId, 0), () -> assertStudyError(
                () -> studies.transferLeadership(leader, studyId, member, 0), StudyErrorCode.STUDY_CLOSED));
        assertThat(studies.detail(member, studyId).allowedActions()).isEmpty();
    }

    private void assertStudyError(Runnable action, StudyErrorCode expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));
    }

    private void overlap(Runnable first, Runnable second) throws Exception {
        try (var worker = Executors.newSingleThreadExecutor()) {
            var pending = new TransactionTemplate(transactions).execute(status -> {
                first.run();
                var started = new CompletableFuture<Void>();
                var waiting = worker.submit(() -> {
                    started.complete(null);
                    second.run();
                });
                started.orTimeout(10, TimeUnit.SECONDS).join();
                assertThatThrownBy(() -> waiting.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return waiting;
            });
            pending.get(10, TimeUnit.SECONDS);
        }
    }

    private void setRole(StudyRole role) {
        studies.updateMemberRole(leader, studyId, member, role);
    }

    private void withdrawMember() {
        withdrawal.execute(member, new WithdrawalIn(PASSWORD));
    }

    private ResultActions change(long callerId, long targetId, String body) throws Exception {
        return mvc.perform(roleRequest(targetId, body).with(user(principal(callerId))).with(csrf()));
    }

    private MockHttpServletRequestBuilder roleRequest(long targetId, String body) {
        return patch("/api/studies/{id}/members/{userId}/role", studyId, targetId)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private LoginUserDetails principal(long id) {
        return new LoginUserDetails(new LoginAccount(id, "member@example.test", null, "USER", true));
    }

    private long register(String name, String hash) {
        return registration.registerEmail(UUID.randomUUID() + "@example.test", hash, name);
    }

    private long createStudy(long creator) {
        return studies.create(creator, new StudyCreateIn("운영자 테스트", "역할 관리", null, Map.of())).id();
    }

    private void joinFixture(long id, long userId) {
        jdbc.update("insert into study_members(study_id,user_id) values (?,?)", id, userId);
    }
}
