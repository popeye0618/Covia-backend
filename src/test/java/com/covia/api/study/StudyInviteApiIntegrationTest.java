package com.covia.api.study;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.mail.api.EmailMessage;
import com.covia.api.global.mail.api.EmailSender;
import com.covia.api.global.util.InviteTokenGenerator;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.repository.StudyInviteStore;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.service.StudyService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import jakarta.persistence.EntityManager;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.study.lifecycle-enabled=true")
class StudyInviteApiIntegrationTest {

    private static final String PASSWORD = "StudyTest123!";
    @Autowired WebApplicationContext context;
    @Autowired UserRegistration registration;
    @Autowired StudyService studies;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JsonMapper json;
    @Autowired StringRedisTemplate redis;
    @Value("${app.study-invite.namespace}") String inviteNamespace;
    @MockitoBean EmailSender emailSender;
    @MockitoSpyBean StudyMemberRepository members;
    @MockitoSpyBean StudyInviteStore inviteStore;

    private final List<Account> accounts = new ArrayList<>();
    private final List<String> codes = new ArrayList<>();
    private MockMvc mvc;
    private MockMvc browserMvc;
    private Account leader;
    private Account first;
    private Account second;
    private long studyId;

    @BeforeEach
    void setUp() throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        browserMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSessionRepositoryFilter", Filter.class))
                .apply(springSecurity()).build();
        leader = register("스터디장");
        first = register("첫 번째 회원");
        second = register("두 번째 회원");
        studyId = createStudy(leader);
    }

    @AfterEach
    void cleanup() {
        for (String code : codes) {
            redis.delete(key(code));
        }
        for (Account account : accounts) {
            jdbc.update("delete from studies where created_by_user_id=?", account.id());
        }
        for (Account account : accounts) {
            jdbc.update("delete from auth_identities where user_id=?", account.id());
            jdbc.update("delete from users where id=?", account.id());
        }
    }

    @Test
    void sharedCodePreviewsWithoutJoiningAndRemainsReusableForMultipleMembers() throws Exception {
        String code = issueCode();
        assertThat(code).matches("[A-HJ-NP-Z2-9]{8}");
        assertThat(redis.getExpire(key(code))).isBetween(3_590L, 3_600L);
        var stored = json.readValue(redis.opsForValue().get(key(code)), StudyInviteStore.InviteData.class);
        assertThat(stored.recipientEmail()).isNull();

        preview(code).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.studyId").value(studyId))
                .andExpect(jsonPath("$.data.studyTitle").value("참여 테스트"))
                .andExpect(jsonPath("$.data.emailRestricted").value(false))
                .andExpect(jsonPath("$.data.expiresAt").exists())
                .andExpect(jsonPath("$.data.recipientEmail").doesNotExist());
        assertThat(memberCount()).isEqualTo(1);

        join(first, "  " + code.toLowerCase(java.util.Locale.ROOT) + "  ")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        join(second, code).andExpect(status().isOk());
        join(first, code).andExpect(status().isOk());

        assertThat(memberCount()).isEqualTo(3);
        assertThat(redis.hasKey(key(code))).isTrue();
        read(first, "/api/studies/" + studyId + "/members")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(3)));
        verifyNoInteractions(emailSender);
    }

    @Test
    void joinedMemberSeesAppointmentAndRemovalWithTheSameSessionCookie() throws Exception {
        String code = issueCode();
        join(first, code).andExpect(status().isOk());
        mvc.perform(patch("/api/studies/{id}/permissions", studyId).with(user(principal(leader))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"permissions\":{\"CREATE_SESSION\":\"LEADER_AND_OPERATORS\"}}"))
                .andExpect(status().isOk());

        var login = browserPost("/api/auth/login", browserCsrf(null), Map.of("email", first.email(), "password", PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse();
        var browser = browserCsrf(login.getCookie("SESSION"));
        try {
            browserMvc.perform(get("/api/studies/{id}", studyId).cookie(browser.cookie()))
                    .andExpect(jsonPath("$.data.myRole").value("MEMBER"))
                    .andExpect(jsonPath("$.data.allowedActions", not(hasItem("CREATE_SESSION"))));
            for (String role : List.of("OPERATOR", "MEMBER")) {
                for (int attempt = 0; attempt < 2; attempt++) {
                    mvc.perform(patch("/api/studies/{id}/members/{userId}/role", studyId, first.id())
                                    .with(user(principal(leader))).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                                    .content(json.writeValueAsString(Map.of("role", role))))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value(role))
                            .andExpect(jsonPath("$.data.userId").value(first.id()))
                            .andExpect(jsonPath("$.data.memberId").isNumber())
                            .andExpect(jsonPath("$.data.displayName").value("첫 번째 회원"))
                            .andExpect(jsonPath("$.data.joinedAt").isString());
                }
                var detail = browserMvc.perform(get("/api/studies/{id}", studyId).cookie(browser.cookie()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.myRole").value(role));
                if ("OPERATOR".equals(role)) {
                    detail.andExpect(jsonPath("$.data.allowedActions", hasItem("CREATE_SESSION")));
                } else {
                    detail.andExpect(jsonPath("$.data.allowedActions", not(hasItem("CREATE_SESSION"))));
                }
                browserMvc.perform(get("/api/studies/{id}/members", studyId).cookie(browser.cookie()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data[1].userId").value(first.id()))
                        .andExpect(jsonPath("$.data[1].role").value(role));
            }
        } finally {
            browserPost("/api/auth/logout", browser, Map.of()).andExpect(status().isOk());
        }
    }

    @Test
    void emailInvitationBindsToTheRecipientInsteadOfTheSessionEmailClaim() throws Exception {
        String code = sendInvite("  " + first.email().toUpperCase(java.util.Locale.ROOT) + "  ");
        preview(code).andExpect(status().isOk()).andExpect(jsonPath("$.data.emailRestricted").value(true));
        assertThat(memberCount()).isEqualTo(1);

        join(second, code).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVITE_ERR-003"));
        // 세션의 이메일 문자열을 바꿔도 DB의 수신자 계정과 일치해야 한다.
        var forged = new LoginUserDetails(new LoginAccount(second.id(), first.email(), null, "USER", true));
        mvc.perform(post("/api/study-invites/email/accept").with(user(forged)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(tokenBody(code)))
                .andExpect(status().isForbidden());

        jdbc.update("update auth_identities set status='REVOKED' where user_id=?", first.id());
        join(first, code).andExpect(status().isForbidden());
        jdbc.update("update auth_identities set status='ACTIVE' where user_id=?", first.id());
        join(first, code).andExpect(status().isOk());
        assertThat(memberCount()).isEqualTo(2);
    }

    @Test
    void invitedNonMemberCanVerifyEmailSignUpLogInAndJoinWithRealSessionCookies() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        String inviteCode = sendInvite(email);
        assertThat(jdbc.queryForObject("select count(*) from auth_identities where provider_subject=?",
                Long.class, email)).isZero();
        clearInvocations(emailSender);

        Browser before = browserCsrf(null);
        browserPost("/api/study-invites/email/accept", before, Map.of("token", inviteCode))
                .andExpect(status().isUnauthorized());
        browserPost("/api/auth/signup/email/code", before, Map.of("email", email)).andExpect(status().isOk());
        var mail = ArgumentCaptor.forClass(EmailMessage.class);
        verify(emailSender).sendEmail(mail.capture());
        var matcher = Pattern.compile(">([0-9]{6})</p>").matcher(mail.getValue().htmlBody());
        assertThat(matcher.find()).isTrue();
        browserPost("/api/auth/signup/email/verify", before,
                Map.of("email", email, "code", matcher.group(1))).andExpect(status().isOk());
        browserPost("/api/auth/signup", before,
                Map.of("email", email, "password", PASSWORD, "displayName", "새 회원"))
                .andExpect(status().isCreated());
        long newId = jdbc.queryForObject("select user_id from auth_identities where provider_subject=?", Long.class, email);
        accounts.add(new Account(newId, email));
        browserMvc.perform(get("/api/auth/session").cookie(before.cookie())).andExpect(status().isUnauthorized());

        var login = browserPost("/api/auth/login", before, Map.of("email", email, "password", PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse();
        Cookie authenticated = login.getCookie("SESSION");
        assertThat(authenticated).isNotNull();
        assertThat(authenticated.getValue()).isNotEqualTo(before.cookie().getValue());
        Browser loggedIn = browserCsrf(authenticated);
        browserMvc.perform(get("/api/study-invites/received").cookie(loggedIn.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].recipientEmail").value(email));
        browserPost("/api/study-invites/email/accept", loggedIn, Map.of("token", inviteCode))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        browserMvc.perform(get("/api/study-invites/received").cookie(loggedIn.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        browserMvc.perform(get("/api/studies/{id}/members", studyId).cookie(loggedIn.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[1].userId").value(newId));
    }

    @Test
    void expiredMissingAndInvalidCodesNeverCreateMemberships() throws Exception {
        String code = issueCode();
        redis.expire(key(code), Duration.ofMillis(50));
        await().atMost(Duration.ofSeconds(3)).until(() -> Boolean.FALSE.equals(redis.hasKey(key(code))));
        preview(code).andExpect(status().isNotFound());
        join(first, code).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("INVITE_ERR-001"));

        String stalePayload = issueCode();
        var expired = new StudyInviteStore.InviteData(studyId, leader.id(), null, Instant.now().minusSeconds(1), 0L);
        redis.opsForValue().set(key(stalePayload), json.writeValueAsString(expired), Duration.ofMinutes(1));
        join(first, stalePayload).andExpect(status().isNotFound());

        for (String body : List.of("{}", "{\"code\":null}", "{\"code\":\"\"}",
                "{\"code\":\"ABCD0123\"}", "{\"code\":\"SHORT\"}",
                "{\"code\":\"ABCD2345\",\"userId\":1}")) {
            write(first, "/api/study-invites/join", body).andExpect(status().isBadRequest());
        }
        assertThat(memberCount()).isEqualTo(1);
    }

    @Test
    void simultaneousJoinsByTheSameAccountCreateExactlyOneMembership() throws Exception {
        String code = issueCode();
        concurrently(List.of(() -> joinSuccessfully(first, code), () -> joinSuccessfully(first, code)));
        assertThat(memberCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from study_members where study_id=? and user_id=?",
                Long.class, studyId, first.id())).isOne();
    }

    @Test
    void simultaneousJoinsWithDifferentCodesStillCreateExactlyOneMembership() throws Exception {
        String a = issueCode();
        String b = issueCode();
        concurrently(List.of(() -> joinSuccessfully(first, a), () -> joinSuccessfully(first, b)));
        assertThat(memberCount()).isEqualTo(2);
    }

    @Test
    void differentAccountsCanJoinConcurrentlyUsingTheSameSharedCode() throws Exception {
        String code = issueCode();
        concurrently(List.of(() -> joinSuccessfully(first, code), () -> joinSuccessfully(second, code)));
        assertThat(memberCount()).isEqualTo(3);
        assertThat(redis.hasKey(key(code))).isTrue();
    }

    @Test
    void failedMembershipTransactionRollsBackAndLeavesTheCodeAvailableForRetry() throws Exception {
        String code = issueCode();
        var inserted = new AtomicBoolean();
        doAnswer(call -> {
            StudyMember member = call.getArgument(0);
            entityManager.persist(member);
            entityManager.flush();
            inserted.set(true);
            throw new DataIntegrityViolationException("forced failure after membership insert");
        }).when(members).save(any(StudyMember.class));
        join(first, code).andExpect(status().isInternalServerError());
        assertThat(inserted.get()).isTrue();
        assertThat(memberCount()).isEqualTo(1);
        assertThat(redis.hasKey(key(code))).isTrue();

        reset(members);
        join(first, code).andExpect(status().isOk());
        assertThat(memberCount()).isEqualTo(2);
    }

    @Test
    void onlyActiveLeadersCanIssueAndMembershipCannotBeCreatedWithoutAuthenticationOrCsrf() throws Exception {
        String code = issueCode();
        mvc.perform(post("/api/studies/{id}/invite-codes", studyId).with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/study-invites/join").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(codeBody(code)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/study-invites/join").with(user(principal(first)))
                        .contentType(MediaType.APPLICATION_JSON).content(codeBody(code)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/studies/{id}/invite-codes", studyId).with(user(principal(leader))))
                .andExpect(status().isForbidden());
        write(first, "/api/studies/" + studyId + "/invite-codes", "{}").andExpect(status().isNotFound());

        join(first, code).andExpect(status().isOk());
        for (String role : List.of("MEMBER", "OPERATOR")) {
            jdbc.update("update study_members set member_role=? where study_id=? and user_id=?", role, studyId, first.id());
            write(first, "/api/studies/" + studyId + "/invite-codes", "{}").andExpect(status().isForbidden());
            write(first, "/api/studies/" + studyId + "/email-invites", json.writeValueAsString(Map.of("email", second.email())))
                    .andExpect(status().isForbidden());
        }
        jdbc.update("update users set status='SUSPENDED' where id=?", leader.id());
        write(leader, "/api/studies/" + studyId + "/invite-codes", "{}").andExpect(status().isNotFound());
        jdbc.update("update users set status='ACTIVE' where id=?", leader.id());
        verifyNoInteractions(emailSender);
    }

    @Test
    void inactiveAccountsAndFormerMembersCannotUseOldInvitesToRegainAccess() throws Exception {
        String code = issueCode();
        for (String state : List.of("SUSPENDED", "WITHDRAWN")) {
            jdbc.update("update users set status=? where id=?", state, first.id());
            join(first, code).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INVITE_ERR-004"));
        }
        jdbc.update("update users set status='ACTIVE' where id=?", first.id());
        join(first, code).andExpect(status().isOk());
        for (String state : List.of("LEFT", "REMOVED")) {
            jdbc.update("update study_members set member_status=?,left_at=? where study_id=? and user_id=?",
                    state, LocalDateTime.now(), studyId, first.id());
            join(first, code).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVITE_ERR-005"));
            read(first, "/api/studies/" + studyId + "/members").andExpect(status().isNotFound());
        }
        assertThat(memberCount()).isEqualTo(2);
    }

    @Test
    void deletedStudiesAndCodesFromFormerLeadersCannotBeUsed() throws Exception {
        String code = issueCode();
        join(first, code).andExpect(status().isOk());
        jdbc.update("update studies set leader_user_id=? where id=?", first.id(), studyId);
        preview(code).andExpect(status().isNotFound());
        join(second, code).andExpect(status().isNotFound());
        jdbc.update("update studies set leader_user_id=?,deleted_at=now() where id=?", leader.id(), studyId);
        preview(code).andExpect(status().isNotFound());
        join(second, code).andExpect(status().isNotFound());
        assertThat(memberCount()).isEqualTo(2);
    }

    @Test
    void memberListReturnsOnlyPublicMemberFieldsAndDerivesTheCurrentLeaderRole() throws Exception {
        String code = issueCode();
        join(first, code).andExpect(status().isOk());
        join(second, code).andExpect(status().isOk());
        jdbc.update("update study_members set member_role='OPERATOR' where study_id=? and user_id=?", studyId, second.id());
        long firstMemberId = jdbc.queryForObject("select id from study_members where study_id=? and user_id=?",
                Long.class, studyId, first.id());

        for (Account viewer : List.of(leader, first, second)) {
            var response = read(viewer, "/api/studies/" + studyId + "/members").andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(3)))
                    .andExpect(jsonPath("$.data[0].userId").value(leader.id()))
                    .andExpect(jsonPath("$.data[0].role").value("LEADER"))
                    .andExpect(jsonPath("$.data[1].userId").value(second.id()))
                    .andExpect(jsonPath("$.data[1].role").value("OPERATOR"))
                    .andExpect(jsonPath("$.data[2].memberId").value(firstMemberId))
                    .andExpect(jsonPath("$.data[2].displayName").value("첫 번째 회원"))
                    .andExpect(jsonPath("$.data[2].role").value("MEMBER"))
                    .andExpect(jsonPath("$.data[2].joinedAt").exists()).andReturn().getResponse();
            for (var member : json.readTree(response.getContentAsByteArray()).at("/data")) {
                assertThat(member.propertyNames()).containsExactlyInAnyOrder("memberId", "userId", "displayName", "role", "joinedAt");
            }
        }
        jdbc.update("update studies set leader_user_id=? where id=?", first.id(), studyId);
        read(first, "/api/studies/" + studyId + "/members").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].memberId").value(firstMemberId))
                .andExpect(jsonPath("$.data[0].role").value("LEADER"))
                .andExpect(jsonPath("$.data[2].userId").value(leader.id()))
                .andExpect(jsonPath("$.data[2].role").value("MEMBER"));
    }

    @Test
    void memberListExcludesInactiveMembershipsAndAccounts() throws Exception {
        String code = issueCode();
        join(first, code).andExpect(status().isOk());
        for (String state : List.of("LEFT", "REMOVED")) {
            jdbc.update("update study_members set member_status=? where study_id=? and user_id=?", state, studyId, first.id());
            read(leader, "/api/studies/" + studyId + "/members").andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(1)));
        }
        jdbc.update("update study_members set member_status='ACTIVE' where study_id=? and user_id=?", studyId, first.id());
        for (String state : List.of("SUSPENDED", "WITHDRAWN")) {
            jdbc.update("update users set status=? where id=?", state, first.id());
            read(leader, "/api/studies/" + studyId + "/members").andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(1)));
            read(first, "/api/studies/" + studyId + "/members").andExpect(status().isNotFound());
        }
    }

    @Test
    void memberListRequiresActiveMembershipInTheRequestedStudy() throws Exception {
        String path = "/api/studies/" + studyId + "/members";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        read(first, path).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("STUDY_ERR-001"));
        var admin = new LoginUserDetails(new LoginAccount(first.id(), first.email(), null, "ADMIN", true));
        mvc.perform(get(path).with(user(admin))).andExpect(status().isNotFound());

        join(first, issueCode()).andExpect(status().isOk());
        long anotherStudy = createStudy(second);
        read(first, "/api/studies/" + anotherStudy + "/members").andExpect(status().isNotFound());
        read(second, path).andExpect(status().isNotFound());
        read(first, "/api/studies/" + Long.MAX_VALUE + "/members").andExpect(status().isNotFound());
        jdbc.update("update studies set deleted_at=now() where id=?", studyId);
        read(first, path).andExpect(status().isNotFound());
    }

    @Test
    void sentAndReceivedListsContainOnlyTheAuthorizedEmailInvitations() throws Exception {
        sendInvite(first.email());
        long inviteId = jdbc.queryForObject("select id from study_invites where study_id=?", Long.class, studyId);
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(inviteId))
                .andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[0].recipientEmail").value(first.email()))
                .andExpect(jsonPath("$.data[0].code").doesNotExist())
                .andExpect(jsonPath("$.data[0].token").doesNotExist())
                .andExpect(jsonPath("$.data[0].tokenHash").doesNotExist());
        read(first, "/api/study-invites/received").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(inviteId))
                .andExpect(jsonPath("$.data[0].inviterDisplayName").value("스터디장"))
                .andExpect(jsonPath("$.data[0].studyTitle").value("참여 테스트"));
        read(second, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/study-invites/received")).andExpect(status().isUnauthorized());
        mvc.perform(get(sentPath())).andExpect(status().isUnauthorized());
        read(first, sentPath()).andExpect(status().isNotFound());
        var forged = new LoginUserDetails(new LoginAccount(second.id(), first.email(), null, "USER", true));
        mvc.perform(get("/api/study-invites/received").with(user(forged)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        join(second, issueCode()).andExpect(status().isOk());
        read(second, sentPath()).andExpect(status().isForbidden());
        jdbc.update("update study_members set member_role='OPERATOR' where study_id=? and user_id=?", studyId, second.id());
        read(second, sentPath()).andExpect(status().isForbidden());
        // 공유 코드는 수신자가 없으므로 이메일 초대 목록에 추가되지 않는다.
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(1)));
    }

    @Test
    void databaseExpirationIsShownInBothListsAndRejectsEmailAcceptance() throws Exception {
        String code = sendInvite(first.email());
        jdbc.update("update study_invites set expires_at='2000-01-01' where study_id=?", studyId);
        assertThat(redis.hasKey(key(code))).isFalse();
        for (var request : List.of(read(leader, sentPath()), read(first, "/api/study-invites/received"))) {
            request.andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(1)))
                    .andExpect(jsonPath("$.data[0].status").value("EXPIRED"))
                    .andExpect(jsonPath("$.data[0].code").doesNotExist());
        }
        join(first, code).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from study_invites where study_id=?", Long.class, studyId)).isOne();
        long id = jdbc.queryForObject("select id from study_invites where study_id=?", Long.class, studyId);
        write(first, "/api/study-invites/" + id + "/accept", "{}").andExpect(status().isNotFound());
        preview(code).andExpect(status().isNotFound());
    }

    @Test
    void joiningRemovesTheInvitationFromBothListsAndKeepsAcceptanceHistory() throws Exception {
        String code = sendInvite(first.email());
        join(first, code).andExpect(status().isOk());
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        assertThat(jdbc.queryForObject("""
                select count(*) from study_invites where study_id=? and used_by_user_id=? and used_at is not null
                """, Long.class, studyId, first.id())).isOne();
        join(first, code).andExpect(status().isOk());
        jdbc.update("update study_members set member_status='LEFT' where study_id=? and user_id=?", studyId, first.id());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void sharedCodeParticipationClearsAllInvitesForThatMemberIncludingExpiredOnes() throws Exception {
        sendInvite(first.email());
        jdbc.update("update study_invites set expires_at='2000-01-01' where study_id=?", studyId);
        sendInvite(first.email());
        sendInvite(second.email());
        String sharedCode = issueCode();
        join(first, sharedCode).andExpect(status().isOk());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].recipientEmail").value(second.email()));
        join(second, sharedCode).andExpect(status().isOk());
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        assertThat(redis.hasKey(key(sharedCode))).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from study_invites where study_id=? and used_at is not null",
                Long.class, studyId)).isEqualTo(3);
    }

    @Test
    void membershipAndInvitationAcceptanceRollBackTogether() throws Exception {
        String code = sendInvite(first.email());
        var rollback = new IllegalStateException("forced failure after acceptance");
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            try {
                join(first, code).andExpect(status().isOk());
            } catch (Exception failure) {
                throw new RuntimeException(failure);
            }
            assertThat(memberCount()).isEqualTo(2);
            assertThat(jdbc.queryForObject("select count(*) from study_invites where study_id=? and used_at is not null",
                    Long.class, studyId)).isOne();
            throw rollback;
        })).isSameAs(rollback);
        assertThat(memberCount()).isEqualTo(1);
        read(first, "/api/study-invites/received").andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("PENDING"));
        join(first, code).andExpect(status().isOk());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void failedEmailDeliveryCancelsTheDatabaseInviteAndPreservesSharedCodes() throws Exception {
        String shared = issueCode();
        doThrow(new MailSendException("SMTP unavailable")).when(emailSender).sendEmail(any(EmailMessage.class));
        write(leader, "/api/studies/" + studyId + "/email-invites", json.writeValueAsString(Map.of("email", first.email())))
                .andExpect(status().isInternalServerError());
        var mail = ArgumentCaptor.forClass(EmailMessage.class);
        verify(emailSender).sendEmail(mail.capture());
        String failedToken = emailToken(mail.getValue());
        assertThat(redis.hasKey(key(failedToken))).isFalse();
        assertThat(redis.hasKey(key(shared))).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from study_invites where study_id=? and revoked_at is not null",
                Long.class, studyId)).isOne();
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        join(first, failedToken).andExpect(status().isNotFound());
    }

    @Test
    void inactiveRecipientsAndDeletedStudiesDoNotExposeInvitationLists() throws Exception {
        sendInvite(first.email());
        jdbc.update("update auth_identities set status='REVOKED' where user_id=?", first.id());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        jdbc.update("update auth_identities set status='ACTIVE' where user_id=?", first.id());
        jdbc.update("update users set status='WITHDRAWN' where id=?", first.id());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        jdbc.update("update users set status='ACTIVE' where id=?", first.id());
        jdbc.update("update studies set deleted_at=now() where id=?", studyId);
        read(leader, sentPath()).andExpect(status().isNotFound());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void concurrentEmailIssueAndSharedJoinCannotLeaveAnOutstandingInvitation() throws Exception {
        String code = issueCode();
        var mailStatus = new AtomicInteger();
        concurrently(List.of(
                () -> joinSuccessfully(first, code),
                () -> {
                    int responseStatus = write(leader, "/api/studies/" + studyId + "/email-invites",
                            json.writeValueAsString(Map.of("email", first.email()))).andReturn().getResponse().getStatus();
                    assertThat(responseStatus).isIn(201, 409);
                    mailStatus.set(responseStatus);
                    return null;
                }
        ));
        assertThat(mailStatus.get()).isIn(201, 409);
        assertThat(memberCount()).isEqualTo(2);
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        read(first, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void alreadyParticipatingMembersCannotReceiveAnotherOutstandingInvite() throws Exception {
        join(first, issueCode()).andExpect(status().isOk());
        write(leader, "/api/studies/" + studyId + "/email-invites", json.writeValueAsString(Map.of("email", first.email())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVITE_ERR-007"));
        verifyNoInteractions(emailSender);
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void emailInvitesLast24HoursStoreOnlyAHashAndWorkWithoutTheRedisInviteStore() throws Exception {
        doThrow(new DataAccessResourceFailureException("invite Redis unavailable"))
                .when(inviteStore).issue(anyLong(), anyLong(), anyLong());
        doThrow(new DataAccessResourceFailureException("invite Redis unavailable"))
                .when(inviteStore).requireValid(anyString());
        String token = sendInvite(first.email());
        assertThat(token).hasSize(43);
        var response = read(first, "/api/study-invites/received").andExpect(status().isOk()).andReturn().getResponse();
        var invitation = json.readTree(response.getContentAsByteArray()).at("/data/0");
        Instant created = Instant.parse(invitation.get("createdAt").asString());
        Instant expires = Instant.parse(invitation.get("expiresAt").asString());
        assertThat(Duration.between(created, expires)).isEqualTo(Duration.ofHours(24));
        assertThat(jdbc.queryForObject("select token_hash from study_invites where study_id=?", String.class, studyId))
                .isEqualTo(InviteTokenGenerator.hash(token)).isNotEqualTo(token);
        assertThat(jdbc.queryForObject("select code_value from study_invites where study_id=?", String.class, studyId)).isNull();
        // 발급 후 두 시간이 지난 상태에서도 DB의 남은 22시간을 기준으로 수락한다.
        jdbc.update("""
                update study_invites set created_at=created_at-interval 2 hour,
                    expires_at=expires_at-interval 2 hour where study_id=?
                """, studyId);
        preview(token).andExpect(status().isOk());
        join(first, token).andExpect(status().isOk());
        verifyNoInteractions(inviteStore);
    }

    @Test
    void receivedInviteCanBeAcceptedByIdOnlyByItsAuthenticatedRecipient() throws Exception {
        sendInvite(first.email());
        long id = jdbc.queryForObject("select id from study_invites where study_id=?", Long.class, studyId);
        String path = "/api/study-invites/" + id + "/accept";
        mvc.perform(post(path).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post(path).with(user(principal(first)))).andExpect(status().isForbidden());
        write(second, path, "{}").andExpect(status().isForbidden());
        write(first, path, "{}").andExpect(status().isOk());
        write(first, path, "{}").andExpect(status().isOk());
        assertThat(memberCount()).isEqualTo(2);
        read(first, "/api/study-invites/received").andExpect(jsonPath("$.data").isEmpty());
        jdbc.update("update study_members set member_status='REMOVED' where study_id=? and user_id=?", studyId, first.id());
        write(first, path, "{}").andExpect(status().isConflict());
    }

    @Test
    void databaseRevocationImmediatelyBlocksBothEmailAcceptancePaths() throws Exception {
        String token = sendInvite(first.email());
        long id = jdbc.queryForObject("select id from study_invites where study_id=?", Long.class, studyId);
        jdbc.update("update study_invites set revoked_at=now() where id=?", id);
        preview(token).andExpect(status().isNotFound());
        join(first, token).andExpect(status().isNotFound());
        write(first, "/api/study-invites/" + id + "/accept", "{}").andExpect(status().isNotFound());
        assertThat(memberCount()).isEqualTo(1);
    }

    @Test
    void concurrentEmailTokenAndListAcceptanceCreateOneMembership() throws Exception {
        String token = sendInvite(first.email());
        long id = jdbc.queryForObject("select id from study_invites where study_id=?", Long.class, studyId);
        concurrently(List.of(() -> joinSuccessfully(first, token), () -> {
            write(first, "/api/study-invites/" + id + "/accept", "{}").andExpect(status().isOk());
            return null;
        }));
        assertThat(memberCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select used_by_user_id from study_invites where id=?", Long.class, id))
                .isEqualTo(first.id());
        read(leader, sentPath()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void migratedEightCharacterEmailTokensAreAcceptedUsingOnlyTheDatabase() throws Exception {
        String legacy = "ABCD2345";
        jdbc.update("""
                insert into study_invites(study_id,issued_by_user_id,code_value,token_hash,recipient_email,expires_at)
                values (?,?,?,sha2(?,256),?,utc_timestamp()+interval 1 hour)
                """, studyId, leader.id(), legacy, legacy, first.email());
        assertThat(redis.hasKey(key(legacy))).isFalse();
        mvc.perform(post("/api/study-invites/email/preview").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(tokenBody(legacy)))
                .andExpect(status().isOk());
        write(first, "/api/study-invites/email/accept", tokenBody(legacy)).andExpect(status().isOk());
        assertThat(memberCount()).isEqualTo(2);
    }

    @Test
    void leftoverRedisEmailCodesCannotBypassTheDatabase() throws Exception {
        String legacy = "ABCD2345";
        codes.add(legacy);
        redis.opsForValue().set(key(legacy), json.writeValueAsString(new StudyInviteStore.InviteData(
                studyId, leader.id(), first.email(), Instant.now().plusSeconds(3600), 0L)), Duration.ofHours(1));
        preview(legacy).andExpect(status().isNotFound());
        join(first, legacy).andExpect(status().isNotFound());
        write(first, "/api/study-invites/email/accept", tokenBody(legacy)).andExpect(status().isNotFound());
        assertThat(memberCount()).isEqualTo(1);
    }

    @Test
    void emailAcceptanceRequiresCsrfAuthenticationAndAValidCaseSensitiveToken() throws Exception {
        String token = sendInvite(first.email());
        mvc.perform(post("/api/study-invites/email/accept").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(tokenBody(token)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/study-invites/email/accept").with(user(principal(first)))
                        .contentType(MediaType.APPLICATION_JSON).content(tokenBody(token)))
                .andExpect(status().isForbidden());
        String changed = (token.charAt(0) == 'a' ? 'b' : 'a') + token.substring(1);
        join(first, changed).andExpect(status().isNotFound());
        for (String body : List.of("{}", "{\"token\":null}", "{\"token\":\"bad\"}",
                "{\"code\":\"ABCD2345\"}", json.writeValueAsString(Map.of("token", token, "userId", first.id())))) {
            write(first, "/api/study-invites/email/accept", body).andExpect(status().isBadRequest());
        }
        assertThat(memberCount()).isEqualTo(1);
    }

    @Test
    void successionAndClosureAreVisibleWithBothOriginalSessionCookies() throws Exception {
        join(first, issueCode()).andExpect(status().isOk());
        long independent = createStudy(leader);
        Browser former = loginBrowser(leader);
        Browser successor = loginBrowser(first);
        String path = "/api/studies/" + studyId;
        try {
            browserMvc.perform(patch(path + "/leader").cookie(former.cookie()).header("X-CSRF-TOKEN", former.csrfToken())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("newLeaderUserId", first.id(), "expectedLeaderVersion", 0))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.myRole").value("MEMBER"))
                    .andExpect(jsonPath("$.data.leaderUserId").value(first.id()))
                    .andExpect(jsonPath("$.data.leaderVersion").value(1));
            browserMvc.perform(get(path).cookie(successor.cookie())).andExpect(jsonPath("$.data.myRole").value("LEADER"));
            browserPost(path + "/close", former, Map.of("expectedLeaderVersion", 0)).andExpect(status().isForbidden());

            var closed = browserPost(path + "/close", successor, Map.of("expectedLeaderVersion", 1))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("CLOSED"))
                    .andExpect(jsonPath("$.data.allowedActions").isEmpty()).andReturn().getResponse();
            String closedAt = json.readTree(closed.getContentAsByteArray()).at("/data/closedAt").asString();
            browserPost(path + "/close", successor, Map.of("expectedLeaderVersion", 1)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.closedAt").value(closedAt));
            browserMvc.perform(get("/api/studies").cookie(successor.cookie()))
                    .andExpect(jsonPath("$.data[0].status").value("CLOSED"));
            browserMvc.perform(get(path).cookie(former.cookie())).andExpect(jsonPath("$.data.closedAt").value(closedAt));
            browserMvc.perform(get(path + "/members").cookie(former.cookie())).andExpect(jsonPath("$.data", hasSize(2)));

            browserMvc.perform(delete(path + "/members/me").cookie(former.cookie())
                    .header("X-CSRF-TOKEN", former.csrfToken())).andExpect(status().isOk());
            browserMvc.perform(get(path).cookie(former.cookie())).andExpect(status().isNotFound());
            browserMvc.perform(get("/api/studies/{id}", independent).cookie(former.cookie()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.data.myRole").value("LEADER"));
        } finally {
            browserPost("/api/auth/logout", former, Map.of()).andExpect(status().isOk());
            browserPost("/api/auth/logout", successor, Map.of()).andExpect(status().isOk());
        }
    }

    @Test
    void returningLeaderCannotReviveOrBulkAcceptInvitationsFromAnEarlierTerm() throws Exception {
        String oldCode = issueCode();
        // V13 Redis 값에는 버전 필드가 없다. 새 서버에서 원래 유효기간으로 참여할 수 있다.
        assertThat(json.readTree(redis.opsForValue().get(key(oldCode))).has("leaderVersion")).isFalse();
        join(first, oldCode).andExpect(status().isOk());
        String oldToken = sendInvite(second.email());
        long oldId = inviteId(oldToken);
        transfer(leader, first, 0).andExpect(status().isOk());
        transfer(first, leader, 1).andExpect(status().isOk()).andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        transfer(leader, first, 0).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STUDY_ERR-009"));
        write(leader, "/api/studies/" + studyId + "/close", "{\"expectedLeaderVersion\":0}")
                .andExpect(status().isConflict());

        assertInvitesUnavailable(oldCode, oldToken, oldId);
        String freshToken = sendInvite(second.email());
        String freshCode = issueCode();
        assertThat(json.readTree(redis.opsForValue().get(key(freshCode))).path("leaderVersion").asLong()).isEqualTo(2);
        preview(freshToken).andExpect(status().isOk());
        join(second, freshCode).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select used_at is null from study_invites where id=?", Boolean.class, oldId)).isTrue();
        assertThat(jdbc.queryForObject("select used_by_user_id from study_invites where id=?", Long.class,
                inviteId(freshToken))).isEqualTo(second.id());
    }

    @Test
    void closingTheStudyBlocksIssuancePreviewJoinAndBothEmailAcceptancePaths() throws Exception {
        String code = issueCode();
        String token = sendInvite(second.email());
        long id = inviteId(token);
        write(leader, "/api/studies/" + studyId + "/close", "{\"expectedLeaderVersion\":0}").andExpect(status().isOk());

        assertInvitesUnavailable(code, token, id);
        write(leader, "/api/studies/" + studyId + "/invite-codes", "{}").andExpect(status().isConflict());
        clearInvocations(emailSender);
        write(leader, "/api/studies/" + studyId + "/email-invites", json.writeValueAsString(Map.of("email", second.email())))
                .andExpect(status().isConflict());
        verifyNoInteractions(emailSender);
        assertThat(memberCount()).isOne();
    }

    @Test
    void joinsWaitingForClosureCannotCreateMembersOrConsumeTheEmailInvite() throws Exception {
        String code = issueCode();
        String token = sendInvite(second.email());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var attempts = new TransactionTemplate(transactions).execute(status -> {
                studies.close(leader.id(), studyId, 0);
                var started = new CountDownLatch(2);
                var codeRequest = workers.submit(() -> {
                    started.countDown();
                    return join(first, code);
                });
                var emailRequest = workers.submit(() -> {
                    started.countDown();
                    return join(second, token);
                });
                await().atMost(Duration.ofSeconds(5)).until(() -> started.getCount() == 0);
                var waiting = List.of(codeRequest, emailRequest);
                for (var request : waiting) {
                    assertThatThrownBy(() -> request.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                }
                return waiting;
            });
            for (var request : attempts) {
                request.get(10, TimeUnit.SECONDS).andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("INVITE_ERR-001"));
            }
        }
        assertThat(memberCount()).isOne();
        assertThat(jdbc.queryForObject("select used_at is null from study_invites where id=?", Boolean.class, inviteId(token))).isTrue();
    }

    private void assertInvitesUnavailable(String code, String token, long id) throws Exception {
        read(leader, sentPath()).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        read(second, "/api/study-invites/received").andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        for (String invite : List.of(code, token)) {
            preview(invite).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("INVITE_ERR-001"));
            join(second, invite).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("INVITE_ERR-001"));
        }
        write(second, "/api/study-invites/" + id + "/accept", "{}").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVITE_ERR-001"));
    }

    private long inviteId(String token) {
        return jdbc.queryForObject("select id from study_invites where token_hash=?", Long.class, InviteTokenGenerator.hash(token));
    }

    private ResultActions transfer(Account from, Account to, long version) throws Exception {
        return mvc.perform(patch("/api/studies/{id}/leader", studyId).with(user(principal(from))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("newLeaderUserId", to.id(), "expectedLeaderVersion", version))));
    }

    private Browser loginBrowser(Account account) throws Exception {
        var response = browserPost("/api/auth/login", browserCsrf(null), Map.of("email", account.email(), "password", PASSWORD))
                .andExpect(status().isOk()).andReturn().getResponse();
        return browserCsrf(response.getCookie("SESSION"));
    }

    private String sentPath() {
        return "/api/studies/" + studyId + "/invites";
    }

    private Account register(String name) {
        String email = UUID.randomUUID() + "@example.test";
        var account = new Account(registration.registerEmail(email, encoder.encode(PASSWORD), name), email);
        accounts.add(account);
        return account;
    }

    private long createStudy(Account owner) throws Exception {
        var response = write(owner, "/api/studies", "{\"title\":\"참여 테스트\",\"purpose\":\"학습\"}")
                .andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).at("/data/id").asLong();
    }

    private String issueCode() throws Exception {
        var response = write(leader, "/api/studies/" + studyId + "/invite-codes", "{}")
                .andExpect(status().isCreated()).andReturn().getResponse();
        String code = json.readTree(response.getContentAsByteArray()).at("/data/code").asString();
        codes.add(code);
        return code;
    }

    private String sendInvite(String email) throws Exception {
        clearInvocations(emailSender);
        write(leader, "/api/studies/" + studyId + "/email-invites", json.writeValueAsString(Map.of("email", email)))
                .andExpect(status().isCreated());
        var mail = ArgumentCaptor.forClass(EmailMessage.class);
        verify(emailSender).sendEmail(mail.capture());
        assertThat(mail.getValue().to()).isEqualTo(email.strip().toLowerCase(java.util.Locale.ROOT));
        return emailToken(mail.getValue());
    }

    private String emailToken(EmailMessage mail) {
        var matcher = Pattern.compile("#token=([A-Za-z0-9_-]{43})").matcher(mail.htmlBody());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private LoginUserDetails principal(Account account) {
        return new LoginUserDetails(new LoginAccount(account.id(), account.email(), null, "USER", true));
    }

    private ResultActions write(Account account, String path, String body) throws Exception {
        return mvc.perform(post(path).with(user(principal(account))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions read(Account account, String path) throws Exception {
        return mvc.perform(get(path).with(user(principal(account))));
    }

    private ResultActions join(Account account, String code) throws Exception {
        if (code.strip().length() == 43) {
            return write(account, "/api/study-invites/email/accept", tokenBody(code));
        }
        return write(account, "/api/study-invites/join", codeBody(code));
    }

    private Void joinSuccessfully(Account account, String code) throws Exception {
        join(account, code).andExpect(status().isOk());
        return null;
    }

    private ResultActions preview(String code) throws Exception {
        if (code.strip().length() == 43) {
            return mvc.perform(post("/api/study-invites/email/preview").with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(tokenBody(code)));
        }
        return mvc.perform(post("/api/study-invites/preview").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(codeBody(code)));
    }

    private String codeBody(String code) {
        return json.writeValueAsString(Map.of("code", code));
    }

    private String tokenBody(String token) {
        return json.writeValueAsString(Map.of("token", token));
    }

    private String key(String code) {
        return inviteNamespace + ":code:" + code;
    }

    private long memberCount() {
        return jdbc.queryForObject("select count(*) from study_members where study_id=?", Long.class, studyId);
    }

    private void concurrently(List<Callable<Void>> actions) throws Exception {
        var barrier = new CyclicBarrier(actions.size());
        var synchronizedActions = actions.stream().<Callable<Void>>map(action -> () -> {
            barrier.await(5, TimeUnit.SECONDS);
            return action.call();
        }).toList();
        try (var pool = Executors.newFixedThreadPool(actions.size())) {
            for (var result : pool.invokeAll(synchronizedActions, 15, TimeUnit.SECONDS)) {
                result.get();
            }
        }
    }

    private Browser browserCsrf(Cookie existing) throws Exception {
        var request = get("/api/auth/csrf");
        if (existing != null) {
            request.cookie(existing);
        }
        var response = browserMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
        Cookie current = response.getCookie("SESSION");
        String token = json.readTree(response.getContentAsByteArray()).at("/data/token").asString();
        return new Browser(current != null ? current : existing, token);
    }

    private ResultActions browserPost(String path, Browser browser, Map<String, ?> body) throws Exception {
        return browserMvc.perform(post(path).cookie(browser.cookie()).header("X-CSRF-TOKEN", browser.csrfToken())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private record Account(long id, String email) {}
    private record Browser(Cookie cookie, String csrfToken) {}
}
