package com.covia.api.auth.withdrawal;

import com.covia.api.auth.repository.WithdrawalSessionCleanupTasks;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.service.StudyService;
import com.covia.api.study.service.StudyWithdrawalCallback;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.auth.service.WithdrawalSessionCleanupService;
import com.covia.api.user.api.UserAccountAccess;
import com.covia.api.user.api.UserWithdrawal;
import com.covia.api.user.api.withdrawal.WithdrawalContext;
import com.covia.api.user.repository.UserRepository;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.session.data.redis.namespace=covia:withdrawal-test:${random.uuid}",
        "app.study-session.start-enabled=true"
})
class WithdrawalIntegrationTest {

    private static final String PASSWORD = "Example_1234";
    private final String email = UUID.randomUUID() + "@example.test";
    private final List<Long> fixtureUsers = new ArrayList<>();
    @Autowired WebApplicationContext context;
    @Autowired UserRegistration signup;
    @Autowired StudyService studies;
    @Autowired StudyWithdrawalCallback studyWithdrawal;
    @Autowired TransactionTemplate transactions;
    @Autowired SessionService studySessions;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired JsonMapper json;
    @Autowired WithdrawalSessionCleanupService cleaner;
    @MockitoSpyBean UserWithdrawal withdrawal;
    @MockitoSpyBean UserAccountAccess account;
    @MockitoSpyBean RedisIndexedSessionRepository sessions;
    @MockitoSpyBean WithdrawalSessionCleanupTasks tasks;
    private MockMvc mvc;
    private long owner;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSessionRepositoryFilter", Filter.class))
                .apply(springSecurity()).build();
        owner = register(email);
    }

    @AfterEach
    void cleanFixtures() {
        for (long id : fixtureUsers) {
            sessions.findByPrincipalName("user:" + id).keySet().forEach(sessions::deleteById);
            jdbc.update("delete from withdrawal_session_cleanup where user_id=?", id);
            jdbc.update("delete from studies where created_by_user_id=?", id);
        }
        for (long id : fixtureUsers) {
            jdbc.update("delete from auth_identities where user_id=?", id);
            jdbc.update("delete from users where id=?", id);
        }
    }

    @Test
    void leavesStudiesAndRevokesBothDevices() throws Exception {
        long leader = register(UUID.randomUUID() + "@example.test");
        long joined = study(leader, owner);
        Cookie phone = login();
        Cookie laptop = login();
        assertThat(sessions.findByPrincipalName("user:" + owner)).hasSize(2);

        withdraw(phone, PASSWORD).andExpect(status().isOk());

        assertThat(memberStatus(joined, owner)).isEqualTo("LEFT");
        assertThat(memberStatus(joined, leader)).isEqualTo("ACTIVE");
        assertThat(users.findById(owner).orElseThrow().getDisplayName()).isEqualTo("회원");
        assertThat(jdbc.queryForObject("""
                select count(*) from auth_identities where user_id=? and status='REVOKED'
                and password_hash is null and provider_subject <> ?
                """, Long.class, owner, email)).isOne();
        assertThat(sessions.findByPrincipalName("user:" + owner)).isEmpty();
        for (Cookie cookie : List.of(phone, laptop)) {
            mvc.perform(get("/api/auth/session").cookie(cookie)).andExpect(status().isUnauthorized());
        }
        long newUser = register(email);
        assertThat(newUser).isNotEqualTo(owner);
        assertThat(jdbc.queryForObject("select count(*) from study_members where user_id=?", Long.class, newUser)).isZero();
    }

    @Test
    void leavesTheSeatsOfEveryJoinedStudy() throws Exception {
        long leader = register(UUID.randomUUID() + "@example.test");
        long seated = study(leader, owner);
        long seatedSession = startSession(leader, seated);
        enter(owner, seated, seatedSession);
        enter(leader, seated, seatedSession);
        long otherSeated = study(leader, owner);
        long otherSeatedSession = startSession(leader, otherSeated);
        enter(owner, otherSeated, otherSeatedSession);
        long withoutSeat = study(leader, owner);
        startSession(leader, withoutSeat);
        long notLive = study(leader, owner);
        studySessions.end(leader, notLive, startSession(leader, notLive));
        long alreadyLeft = study(leader, owner);
        startSession(leader, alreadyLeft);
        jdbc.update("update study_members set member_status='LEFT', left_at=now() where study_id=? and user_id=?",
                alreadyLeft, owner);
        clearDisconnectTasks(owner);
        clearDisconnectTasks(leader);

        withdraw(login(), PASSWORD).andExpect(status().isOk());

        assertThat(jdbc.queryForList("select session_id from session_entry_seats where user_id=?", Long.class, owner)).isEmpty();
        assertThat(jdbc.queryForList("select session_id from session_entry_seats where user_id=?", Long.class, leader))
                .containsExactly(seatedSession);
        // 테스트에는 LiveKit 설정이 없으므로 자리가 있던 회차의 작업만 남고, 처리되지 않는다.
        assertThat(disconnectTasks(owner)).containsExactlyInAnyOrder(seatedSession, otherSeatedSession);
        assertThat(disconnectTasks(leader)).isEmpty();
    }

    /** 탈퇴가 스터디를 독점하면, 여러 스터디를 함께 하는 회원들이 동시에 탈퇴할 때 서로를 기다리다 실패할 수 있다. */
    @Test
    void withoutALiveSessionDoesNotWaitForAnotherMembersWithdrawalFromTheSameStudy() throws Exception {
        long leader = register(UUID.randomUUID() + "@example.test");
        long other = register(UUID.randomUUID() + "@example.test");
        long shared = study(leader, owner);
        jdbc.update("insert into study_members(study_id,user_id) values (?,?)", shared, other);
        Cookie browser = login();

        try (var worker = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                studyWithdrawal.execute(new WithdrawalContext(other, LocalDateTime.now()));
                var withdrawal = worker.submit(() -> withdraw(browser, PASSWORD).andExpect(status().isOk()));
                assertThatCode(() -> withdrawal.get(10, TimeUnit.SECONDS)).doesNotThrowAnyException();
            });
        }

        assertThat(memberStatus(shared, owner)).isEqualTo("LEFT");
        assertThat(memberStatus(shared, other)).isEqualTo("LEFT");
    }

    @Test
    void rejectsWrongPasswordAndRefusesToOrphanAnActiveStudy() throws Exception {
        Cookie browser = login();
        long other = register(UUID.randomUUID() + "@example.test");
        long owned = study(owner, other);
        long joined = study(other, owner);
        withdraw(browser, "incorrect").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_ERR-010"));
        withdraw(browser, PASSWORD).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-003"));
        assertThat(memberStatus(owned, owner)).isEqualTo("ACTIVE");
        assertThat(memberStatus(joined, owner)).isEqualTo("ACTIVE");
        assertThat(users.findById(owner).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
        mvc.perform(get("/api/auth/session").cookie(browser)).andExpect(status().isOk());
    }

    @Test
    void withdrawalSucceedsAfterEachLedStudyWasTransferredOrClosed() throws Exception {
        long successor = register(UUID.randomUUID() + "@example.test");
        long transferred = study(owner, successor);
        long solo = studies.create(owner, new StudyCreateIn("단독 스터디", "학습", null, null)).id();
        long joined = study(successor, owner);
        Cookie browser = login();
        studies.transferLeadership(owner, transferred, successor, 0);

        withdraw(browser, PASSWORD).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STUDY_ERR-003"));
        for (long id : List.of(transferred, solo, joined)) {
            assertThat(memberStatus(id, owner)).isEqualTo("ACTIVE");
        }
        assertThat(users.findById(owner).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
        mvc.perform(get("/api/auth/session").cookie(browser)).andExpect(status().isOk());

        var closedAt = studies.close(owner, solo, 0).closedAt();
        withdraw(browser, PASSWORD).andExpect(status().isOk());
        for (long id : List.of(transferred, solo, joined)) {
            assertThat(memberStatus(id, owner)).isEqualTo("LEFT");
        }
        assertThat(studies.detail(successor, transferred).leaderUserId()).isEqualTo(successor);
        assertThat(jdbc.queryForObject("select closed_at from studies where id=? and deleted_at is null",
                java.time.LocalDateTime.class, solo)).isEqualTo(closedAt);
        mvc.perform(get("/api/auth/session").cookie(browser)).andExpect(status().isUnauthorized());
    }

    @Test
    void rollsBackAccountAndMembershipIfCleanupTaskCannotBeRecorded() throws Exception {
        Cookie browser = login();
        long other = register(UUID.randomUUID() + "@example.test");
        long joined = study(other, owner);
        long session = startSession(other, joined);
        enter(owner, joined, session);
        clearDisconnectTasks(owner);
        doThrow(new DataAccessResourceFailureException("injected")).when(tasks).enqueue(owner);
        withdraw(browser, PASSWORD).andExpect(status().isInternalServerError());

        assertThat(memberStatus(joined, owner)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForList("select session_id from session_entry_seats where user_id=?", Long.class, owner))
                .containsExactly(session);
        assertThat(disconnectTasks(owner)).isEmpty();
        assertThat(users.findById(owner).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
        assertThat(login()).isNotNull();
    }

    @Test
    void survivingSessionCanSeeOnlyOldLoginInfoUntilCleanupAndCannotAccessNewAccount() throws Exception {
        Cookie phone = login();
        Cookie laptop = login();
        Cookie tablet = login();
        String oldIndex = "user:" + owner;
        doThrow(new DataAccessResourceFailureException("injected")).when(sessions).findByPrincipalName(oldIndex);
        withdraw(phone, PASSWORD).andExpect(status().isOk());
        doCallRealMethod().when(sessions).findByPrincipalName(oldIndex);
        assertThat(sessions.findByPrincipalName(oldIndex)).hasSize(2);
        mvc.perform(get("/api/auth/session").cookie(laptop)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(owner));
        mvc.perform(get("/api/studies").cookie(laptop)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        withdraw(laptop, PASSWORD).andExpect(status().isConflict());

        long fresh = register(email);
        Cookie newSession = login();
        mvc.perform(get("/api/studies").cookie(newSession)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        assertThat(jdbc.update("update withdrawal_session_cleanup set next_attempt_at=now() where user_id=?", owner)).isOne();
        assertThat(tasks.findDue()).contains(owner);
        // 재시도 검증은 이 테스트가 만든 계정의 작업만 실행한다.
        doReturn(List.of(owner)).when(tasks).findDue();
        cleaner.retryPending();
        assertThat(sessions.findByPrincipalName(oldIndex)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from withdrawal_session_cleanup where user_id=?", Long.class, owner)).isZero();
        mvc.perform(get("/api/auth/session").cookie(tablet)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/session").cookie(newSession)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(fresh));
    }

    @Test
    void loginPublishesIndexedSessionBeforeWithdrawalCanAcquireItsLock() throws Exception {
        Cookie phone = login();
        UserAccountAccess accountSpy = AopTestUtils.getUltimateTargetObject(account);
        var beforeLoginCommit = new CountDownLatch(1);
        var withdrawalAttempted = new CountDownLatch(1);
        var releaseLogin = new CountDownLatch(1);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            // HTTP 응답 전, MySQL이 잠금을 풀기 직전에 Redis 상태를 관찰한다.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    beforeLoginCommit.countDown();
                    awaitLatch(releaseLogin);
                }
            });
            return result;
        }).when(accountSpy).lockAndCheckActive(owner);
        UserWithdrawal withdrawalSpy = AopTestUtils.getUltimateTargetObject(withdrawal);
        doAnswer(call -> {
            withdrawalAttempted.countDown();
            return call.callRealMethod();
        }).when(withdrawalSpy).lockActiveEmailPasswordHash(owner);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var loggingIn = pool.submit(this::login);
            try {
                awaitLatch(beforeLoginCommit);
                assertThat(sessions.findByPrincipalName("user:" + owner).values()).hasSize(2)
                        .allSatisfy(session -> assertThat((Object) session.getAttribute("SPRING_SECURITY_CONTEXT")).isNotNull());
                var withdrawing = pool.submit(() -> withdraw(phone, PASSWORD).andExpect(status().isOk()));
                awaitLatch(withdrawalAttempted);
                assertThatThrownBy(() -> withdrawing.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                releaseLogin.countDown();
                Cookie newCookie = loggingIn.get(10, TimeUnit.SECONDS);
                withdrawing.get(10, TimeUnit.SECONDS);
                assertThat(sessions.findByPrincipalName("user:" + owner)).isEmpty();
                mvc.perform(get("/api/auth/session").cookie(newCookie)).andExpect(status().isUnauthorized());
            } finally {
                releaseLogin.countDown();
            }
        }
    }

    @Test
    void withdrawalThatHoldsLockDeniesLoginEvenAfterPasswordCheckSucceeded() throws Exception {
        Cookie phone = login();
        UserAccountAccess accountSpy = AopTestUtils.getUltimateTargetObject(account);
        var pendingWithdrawal = new CountDownLatch(1);
        var passwordVerified = new CountDownLatch(1);
        var releaseWithdrawal = new CountDownLatch(1);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            pendingWithdrawal.countDown();
            awaitLatch(releaseWithdrawal);
            return result;
        }).when(tasks).enqueue(owner);
        doAnswer(call -> {
            passwordVerified.countDown();
            return call.callRealMethod();
        }).when(accountSpy).lockAndCheckActive(owner);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var withdrawing = pool.submit(() -> withdraw(phone, PASSWORD).andExpect(status().isOk()));
            try {
                awaitLatch(pendingWithdrawal);
                var loggingIn = pool.submit(this::loginRequest);
                awaitLatch(passwordVerified);
                assertThatThrownBy(() -> loggingIn.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                releaseWithdrawal.countDown();
                withdrawing.get(10, TimeUnit.SECONDS);
                loggingIn.get(10, TimeUnit.SECONDS).andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value("AUTH_ERR-009"));
                assertThat(sessions.findByPrincipalName("user:" + owner)).isEmpty();
            } finally {
                releaseWithdrawal.countDown();
            }
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).as("concurrent request reached its checkpoint").isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private long register(String address) {
        long id = signup.registerEmail(address, encoder.encode(PASSWORD), "회원");
        fixtureUsers.add(id);
        return id;
    }

    private long study(long creator, long other) {
        long studyId = studies.create(creator, new StudyCreateIn("스터디", "학습", null, null)).id();
        jdbc.update("insert into study_members(study_id, user_id) values (?, ?)", studyId, other);
        return studyId;
    }

    private long startSession(long leader, long studyId) {
        long session = studySessions.create(leader, studyId, UUID.randomUUID(),
                new SessionCreateIn("회차", "목표", null, null, null, null)).id();
        studySessions.start(leader, studyId, session);
        return session;
    }

    private void enter(long userId, long studyId, long session) {
        liveEntry.join(userId, studyId, session, false, UUID.randomUUID(), null);
    }

    /** 준비하며 입장할 때 생긴 작업을 지워, 탈퇴가 남긴 작업만 보이게 한다. */
    private void clearDisconnectTasks(long userId) {
        jdbc.update("delete from live_disconnect_tasks where user_id=?", userId);
    }

    private List<Long> disconnectTasks(long userId) {
        return jdbc.queryForList("select session_id from live_disconnect_tasks where user_id=?", Long.class, userId);
    }

    private String memberStatus(long studyId, long userId) {
        return jdbc.queryForObject("select member_status from study_members where study_id=? and user_id=?",
                String.class, studyId, userId);
    }

    private Cookie login() throws Exception {
        return loginRequest().andExpect(status().isOk()).andReturn().getResponse().getCookie("SESSION");
    }

    private ResultActions loginRequest() throws Exception {
        var csrf = mvc.perform(get("/api/auth/csrf")).andReturn().getResponse();
        return mvc.perform(post("/api/auth/login").cookie(csrf.getCookie("SESSION"))
                        .header("X-CSRF-TOKEN", token(csrf.getContentAsString()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.createObjectNode().put("email", email).put("password", PASSWORD).toString()));
    }

    private ResultActions withdraw(Cookie cookie, String password) throws Exception {
        var csrf = mvc.perform(get("/api/auth/csrf").cookie(cookie)).andReturn().getResponse();
        return mvc.perform(post("/api/auth/withdrawal").cookie(cookie)
                .header("X-CSRF-TOKEN", token(csrf.getContentAsString()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("password", password))));
    }

    private String token(String body) {
        return json.readTree(body).get("data").get("token").asString();
    }
}
