package com.covia.api.auth.withdrawal;

import com.covia.api.auth.repository.WithdrawalSessionCleanupTasks;
import com.covia.api.auth.service.SignupPersistenceService;
import com.covia.api.auth.service.WithdrawalSessionCleanupService;
import com.covia.api.user.api.UserWithdrawal;
import com.covia.api.user.repository.UserRepository;
import com.covia.api.workspace.entity.Workspace;
import com.covia.api.workspace.entity.WorkspaceMember;
import com.covia.api.workspace.repository.WorkspaceMemberRepository;
import com.covia.api.workspace.repository.WorkspaceRepository;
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
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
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

@SpringBootTest(properties = "spring.session.data.redis.namespace=covia:withdrawal-test:${random.uuid}")
class WithdrawalIntegrationTest {

    private static final String PASSWORD = "Example_1234";
    private final String email = UUID.randomUUID() + "@example.test";
    private final List<Long> fixtureUsers = new ArrayList<>();
    @Autowired WebApplicationContext context;
    @Autowired SignupPersistenceService signup;
    @Autowired UserRepository users;
    @Autowired WorkspaceRepository workspaces;
    @Autowired WorkspaceMemberRepository members;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired JsonMapper json;
    @Autowired WithdrawalSessionCleanupService cleaner;
    @MockitoSpyBean UserWithdrawal account;
    @MockitoSpyBean RedisIndexedSessionRepository sessions;
    @MockitoSpyBean WithdrawalSessionCleanupTasks tasks;
    private MockMvc mvc;
    private long owner;
    private long personal;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSessionRepositoryFilter", Filter.class))
                .apply(springSecurity()).build();
        owner = register(email);
        personal = jdbc.queryForObject("select id from workspaces where personal_owner_user_id=?", Long.class, owner);
    }

    @AfterEach
    void cleanFixtures() {
        for (long id : fixtureUsers) {
            sessions.findByPrincipalName("user:" + id).keySet().forEach(sessions::deleteById);
            jdbc.update("delete from withdrawal_session_cleanup where user_id=?", id);
            jdbc.update("delete from workspace_members where user_id=?", id);
        }
        for (long id : fixtureUsers) {
            jdbc.update("delete from workspaces where owner_user_id=?", id);
            jdbc.update("delete from auth_identities where user_id=?", id);
            jdbc.update("delete from users where id=?", id);
        }
    }

    @Test
    void closesTransfersLeavesAndRevokesBothDevices() throws Exception {
        long target = register(UUID.randomUUID() + "@example.test");
        long transfer = organization(owner, target);
        long close = organization(owner, target);
        long joined = organization(target, owner);
        Cookie phone = login();
        Cookie laptop = login();
        assertThat(sessions.findByPrincipalName("user:" + owner)).hasSize(2);

        withdraw(phone, PASSWORD, List.of(transfer(transfer, target), close(close)))
                .andExpect(status().isOk());

        var closed = workspaces.findById(close).orElseThrow();
        assertThat(closed.getRetentionExpiresAt()).isEqualTo(closed.getClosedAt().plusYears(2));
        assertThat(workspaces.findById(personal).orElseThrow().getClosedAt()).isEqualTo(closed.getClosedAt());
        assertThat(workspaces.findById(transfer).orElseThrow().getOwnerUserId()).isEqualTo(target);
        assertThat(memberStatus(transfer, owner)).isEqualTo("LEFT");
        assertThat(memberStatus(joined, owner)).isEqualTo("LEFT");
        assertThat(memberStatus(close, target)).isEqualTo("ACTIVE");
        assertThat(memberStatus(close, owner)).isEqualTo("ACTIVE");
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
        assertThat(jdbc.queryForObject("select count(*) from workspace_members where user_id=?", Long.class, newUser)).isOne();
    }

    @Test
    void rejectsWrongPasswordIncompleteDuplicateAndInvalidTransferWithoutChangingAnything() throws Exception {
        Cookie browser = login();
        long someone = register(UUID.randomUUID() + "@example.test");
        long org = organization(owner, someone);
        withdraw(browser, "incorrect", List.of(close(org))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AUTH_ERR-010"));
        withdraw(browser, PASSWORD, List.of()).andExpect(status().isBadRequest());
        withdraw(browser, PASSWORD, List.of(close(org), close(org))).andExpect(status().isBadRequest());
        withdraw(browser, PASSWORD, List.of(transfer(org, owner))).andExpect(status().isBadRequest());
        jdbc.update("update workspace_members set member_status='LEFT' where workspace_id=? and user_id=?", org, someone);
        withdraw(browser, PASSWORD, List.of(transfer(org, someone))).andExpect(status().isBadRequest());
        jdbc.update("update workspace_members set member_status='ACTIVE' where workspace_id=? and user_id=?", org, someone);
        jdbc.update("update users set status='SUSPENDED' where id=?", someone);
        withdraw(browser, PASSWORD, List.of(transfer(org, someone))).andExpect(status().isBadRequest());
        assertThat(workspaces.findById(personal).orElseThrow().isClosed()).isFalse();
        assertThat(workspaces.findById(org).orElseThrow().getOwnerUserId()).isEqualTo(owner);
        mvc.perform(get("/api/auth/session").cookie(browser)).andExpect(status().isOk());
    }

    @Test
    void rollsBackAccountAndWorkspaceIfCleanupTaskCannotBeRecorded() throws Exception {
        Cookie browser = login();
        doThrow(new DataAccessResourceFailureException("injected")).when(tasks).enqueue(owner);
        withdraw(browser, PASSWORD, List.of()).andExpect(status().isInternalServerError());

        assertThat(workspaces.findById(personal).orElseThrow().isClosed()).isFalse();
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
        withdraw(phone, PASSWORD, List.of()).andExpect(status().isOk());
        doCallRealMethod().when(sessions).findByPrincipalName(oldIndex);
        assertThat(sessions.findByPrincipalName(oldIndex)).hasSize(2);
        mvc.perform(get("/api/auth/session").cookie(laptop)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(owner));
        mvc.perform(get("/api/workspace").cookie(laptop)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        withdraw(laptop, PASSWORD, List.of()).andExpect(status().isConflict());

        long fresh = register(email);
        Cookie newSession = login();
        mvc.perform(get("/api/workspace").cookie(newSession)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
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
        UserWithdrawal accountSpy = AopTestUtils.getUltimateTargetObject(account);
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
        }).when(accountSpy).isActiveForUpdate(owner);
        doAnswer(call -> {
            withdrawalAttempted.countDown();
            return call.callRealMethod();
        }).when(accountSpy).lockActiveEmailPasswordHash(owner);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var loggingIn = pool.submit(this::login);
            try {
                awaitLatch(beforeLoginCommit);
                assertThat(sessions.findByPrincipalName("user:" + owner).values()).hasSize(2)
                        .allSatisfy(session -> assertThat((Object) session.getAttribute("SPRING_SECURITY_CONTEXT")).isNotNull());
                var withdrawing = pool.submit(() -> withdraw(phone, PASSWORD, List.of()).andExpect(status().isOk()));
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
        UserWithdrawal accountSpy = AopTestUtils.getUltimateTargetObject(account);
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
        }).when(accountSpy).isActiveForUpdate(owner);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var withdrawing = pool.submit(() -> withdraw(phone, PASSWORD, List.of()).andExpect(status().isOk()));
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
        long id = signup.register(address, encoder.encode(PASSWORD), "회원");
        fixtureUsers.add(id);
        return id;
    }

    private long organization(long creator, long other) {
        Workspace space = workspaces.save(Workspace.createOrganization(creator, "조직"));
        members.save(WorkspaceMember.join(space, creator));
        members.save(WorkspaceMember.join(space, other));
        return space.getId();
    }

    private String memberStatus(long space, long user) {
        return jdbc.queryForObject("select member_status from workspace_members where workspace_id=? and user_id=?",
                String.class, space, user);
    }

    private record Decision(long workspaceId, String action, Long newOwnerUserId) {}
    private Decision transfer(long id, long target) { return new Decision(id, "TRANSFER", target); }
    private Decision close(long id) { return new Decision(id, "CLOSE", null); }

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

    private ResultActions withdraw(Cookie cookie, String password, List<Decision> choices) throws Exception {
        var csrf = mvc.perform(get("/api/auth/csrf").cookie(cookie)).andReturn().getResponse();
        return mvc.perform(post("/api/auth/withdrawal").cookie(cookie)
                .header("X-CSRF-TOKEN", token(csrf.getContentAsString()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("password", password, "organizationWorkspaces", choices))));
    }

    private String token(String body) {
        return json.readTree(body).get("data").get("token").asString();
    }
}
