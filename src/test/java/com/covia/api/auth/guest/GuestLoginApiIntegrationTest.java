package com.covia.api.auth.guest;

import com.covia.api.auth.security.GuestAuthenticationToken;
import com.covia.api.auth.security.GuestPrincipal;
import com.covia.api.auth.dto.GuestLoginIn;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.service.GuestLoginSessionIssuer;
import com.covia.api.global.error.BizException;
import com.covia.api.study.api.login.GuestSessionAccess;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.entity.StudyGuest;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.repository.StudyGuestRepository;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.study.service.StudyService;
import com.covia.api.user.api.UserRegistration;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "app.study.lifecycle-enabled=true")
class GuestLoginApiIntegrationTest {
    @Autowired WebApplicationContext context;
    @Autowired UserRegistration registration;
    @Autowired StudyService studyService;
    @Autowired StudyRepository studies;
    @Autowired StudyGuestRepository guests;
    @Autowired StudyMemberRepository members;
    @Autowired PasswordEncoder encoder;
    @Autowired AuthenticationManager manager;
    @Autowired GuestLoginSessionIssuer issuer;
    @Autowired GuestSessionAccess guestAccess;
    @MockitoSpyBean RedisIndexedSessionRepository sessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JsonMapper json;
    private MockMvc mvc;
    private long leader, studyId, otherStudyId, guestId, memberId;
    private String publicId;
    private final String email = "guest@example.test";
    private final String password = "GuestPass123!";

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSessionRepositoryFilter", Filter.class))
                .apply(springSecurity()).build();
        leader = registration.registerEmail(UUID.randomUUID()+"@example.test", encoder.encode(password), "장");
        var study = studyService.create(leader, new StudyCreateIn("게스트 스터디", "학습", null, Map.of()));
        studyId = study.id();
        publicId = study.publicId();
        otherStudyId = studyService.create(leader, new StudyCreateIn("다른 스터디", "학습", null, Map.of())).id();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var guest = guests.save(StudyGuest.createVerified(studyId, email, encoder.encode(password), "게스트", LocalDateTime.now()));
            guestId = guest.getId();
            memberId = members.save(StudyMember.forGuest(studies.findById(studyId).orElseThrow(), guest)).getId();
        });
    }

    @AfterEach
    void clean() {
        sessions.findByPrincipalName("guest:"+guestId).keySet().forEach(sessions::deleteById);
        jdbc.update("delete from study_members where guest_id=?", guestId);
        jdbc.update("delete from study_guests where id=?", guestId);
        jdbc.update("delete from studies where created_by_user_id=?", leader);
        jdbc.update("delete from auth_identities where user_id=?", leader);
        jdbc.update("delete from users where id=?", leader);
    }

    @Test
    void loginRotatesSessionPersistsGuestIndexAndRestrictsApiAndStudy() throws Exception {
        Browser before = csrf(null);
        Cookie cookie = login(before, publicId, email, password).andExpect(status().isOk())
                .andReturn().getResponse().getCookie("SESSION");
        assertThat(cookie).isNotNull();
        assertThat(cookie.getValue()).isNotEqualTo(before.cookie().getValue());
        String sessionId = new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
        var saved = sessions.findById(sessionId);
        assertThat(saved.getMaxInactiveInterval()).isEqualTo(Duration.ofHours(6));
        assertThat(sessions.findByPrincipalName("guest:"+guestId)).containsKey(sessionId);
        SecurityContext security = saved.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThat(security.getAuthentication().getPrincipal()).isEqualTo(new GuestPrincipal(guestId, studyId, memberId));
        assertThat(security.getAuthentication().getCredentials()).isNull();
        mvc.perform(get("/api/auth/session").cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountType").value("GUEST"))
                .andExpect(jsonPath("$.data.authorities.length()").value(1))
                .andExpect(jsonPath("$.data.authorities[0]").value("ROLE_GUEST"));
        mvc.perform(get("/api/studies/"+studyId).cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publicId").value(publicId))
                .andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        mvc.perform(get("/api/studies/"+otherStudyId).cookie(cookie)).andExpect(status().isNotFound());
        Browser current = csrf(cookie);
        mvc.perform(post("/api/studies").cookie(cookie).header("X-CSRF-TOKEN",current.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"x\",\"purpose\":\"y\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/studies/"+studyId).cookie(cookie).header("X-CSRF-TOKEN",current.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/study-invites/received").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(get("/api/studies").cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").cookie(cookie).header("X-CSRF-TOKEN",before.token()))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidCredentialsAndStudyCannotCreateAnAuthenticatedSession() throws Exception {
        Browser browser = csrf(null);
        login(browser, publicId, email, "wrong").andExpect(status().isUnauthorized());
        login(browser, publicId, "missing@example.test", password).andExpect(status().isUnauthorized());
        login(browser, "00000000000000000000000000000000", email, password).andExpect(status().isUnauthorized());
        login(browser, "bad", email, password).andExpect(status().isBadRequest());
        mvc.perform(get("/api/auth/session").cookie(browser.cookie())).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings={"LEFT","REMOVED"})
    void inactiveMemberCannotLogin(String status) throws Exception {
        jdbc.update("update study_members set member_status=? where id=?",status,memberId);
        login(csrf(null),publicId,email,password).andExpect(status().isUnauthorized());
    }

    @Test
    void removalAfterLoginDeniesStudyAndInvalidatesSession() throws Exception {
        Cookie cookie = login(csrf(null), publicId,email,password).andExpect(status().isOk()).andReturn().getResponse().getCookie("SESSION");
        jdbc.update("update study_members set member_status='REMOVED' where id=?",memberId);
        mvc.perform(get("/api/studies/"+studyId).cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get("/api/auth/session").cookie(cookie)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_ERR-012"));
        assertThat(sessions.findByPrincipalName("guest:"+guestId)).isEmpty();
    }

    @Test
    void deletedStudyDeniesOldSessionAndNewLogin() throws Exception {
        Cookie cookie = login(csrf(null),publicId,email,password).andExpect(status().isOk()).andReturn().getResponse().getCookie("SESSION");
        jdbc.update("update studies set deleted_at=now(6) where id=?",studyId);
        mvc.perform(get("/api/studies/"+studyId).cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get("/api/auth/session").cookie(cookie)).andExpect(status().isUnauthorized());
        login(csrf(null),publicId,email,password).andExpect(status().isUnauthorized());
    }

    @Test
    void accountSwitchRequiresLogoutAndLogoutRemovesRedisSession() throws Exception {
        Cookie cookie = login(csrf(null),publicId,email,password).andExpect(status().isOk()).andReturn().getResponse().getCookie("SESSION");
        Browser browser = csrf(cookie);
        login(browser,publicId,email,password).andExpect(status().isConflict());
        mvc.perform(post("/api/auth/login").cookie(cookie).header("X-CSRF-TOKEN",browser.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"member@example.test\",\"password\":\"x\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/auth/logout").cookie(cookie).header("X-CSRF-TOKEN",browser.token()))
                .andExpect(status().isOk()).andExpect(cookie().maxAge("SESSION",0));
        assertThat(sessions.findByPrincipalName("guest:"+guestId)).isEmpty();
        mvc.perform(get("/api/auth/session").cookie(cookie)).andExpect(status().isUnauthorized());
    }

    @Test
    void lockingEligibilityCheckRequiresTheIssuingTransaction() {
        assertThatThrownBy(() -> guestAccess.lockAndCheckActive(studyId, guestId, memberId))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void deletionWinningStudyLockPreventsSessionIssuance() throws Exception {
        var authenticated = manager.authenticate(GuestAuthenticationToken.unauthenticated(studyId,email,password));
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var request = new MockHttpServletRequest();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var deletion = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                studies.findAvailableForUpdate(studyId).orElseThrow();
                held.countDown();
                try { if (!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("release timeout"); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                jdbc.update("delete from study_members where guest_id=?",guestId);
                jdbc.update("delete from study_guests where id=?",guestId);
                jdbc.update("update studies set deleted_at=now(6) where id=?",studyId);
            }));
            assertThat(held.await(5,TimeUnit.SECONDS)).isTrue();
            var issue = executor.submit(() -> { started.countDown(); issuer.issue(authenticated,request,new MockHttpServletResponse()); });
            assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> issue.get(150,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();
            deletion.get(5,TimeUnit.SECONDS);
            assertThatThrownBy(() -> issue.get(5,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .satisfies(ex -> assertThat(((BizException)ex.getCause()).getErrorCode()).isEqualTo(AuthErrorCode.LOGIN_NOT_ALLOWED));
            assertThat(request.getSession(false)).isNull();
        } finally {
            release.countDown(); executor.shutdownNow(); executor.awaitTermination(5,TimeUnit.SECONDS);
        }
    }

    @Test
    void closedStudyAllowsGuestLoginAndLeavingRevokesBothDevices() throws Exception {
        Browser phone = loginGuest();
        studyService.close(leader, studyId, 0);
        Browser laptop = loginGuest();
        String path = "/api/studies/" + studyId;
        for (Browser device : List.of(phone, laptop)) {
            mvc.perform(get(path).cookie(device.cookie())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CLOSED")).andExpect(jsonPath("$.data.allowedActions").isEmpty());
        }
        mvc.perform(delete("/api/studies/{id}/members/me", otherStudyId).cookie(phone.cookie())
                .header("X-CSRF-TOKEN", phone.token())).andExpect(status().isNotFound());
        mvc.perform(post(path + "/close").cookie(phone.cookie()).header("X-CSRF-TOKEN", phone.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedLeaderVersion\":0}")).andExpect(status().isForbidden());
        mvc.perform(patch(path + "/leader").cookie(phone.cookie()).header("X-CSRF-TOKEN", phone.token())
                .contentType(MediaType.APPLICATION_JSON).content("{\"newLeaderUserId\":1,\"expectedLeaderVersion\":0}")).andExpect(status().isForbidden());
        mvc.perform(delete(path + "/members/me").cookie(phone.cookie())).andExpect(status().isForbidden());
        assertThat(sessions.findByPrincipalName("guest:" + guestId)).hasSize(2);

        mvc.perform(delete(path + "/members/me").cookie(phone.cookie()).header("X-CSRF-TOKEN", phone.token()))
                .andExpect(status().isOk());
        assertThat(sessions.findByPrincipalName("guest:" + guestId)).isEmpty();
        for (Browser device : List.of(phone, laptop)) {
            mvc.perform(get(path).cookie(device.cookie())).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/auth/session").cookie(device.cookie())).andExpect(status().isUnauthorized());
        }
        login(csrf(null), publicId, email, password).andExpect(status().isUnauthorized());
    }

    @Test
    void leftGuestCannotReadFromSurvivingCookieWhenRedisIndexCleanupFails() throws Exception {
        Browser phone = loginGuest();
        Browser laptop = loginGuest();
        String index = "guest:" + guestId;
        doThrow(new DataAccessResourceFailureException("cleanup unavailable")).when(sessions).findByPrincipalName(index);
        try {
            mvc.perform(delete("/api/studies/{id}/members/me", studyId).cookie(phone.cookie())
                    .header("X-CSRF-TOKEN", phone.token())).andExpect(status().isOk());
        } finally {
            doCallRealMethod().when(sessions).findByPrincipalName(index);
        }
        assertThat(sessions.findByPrincipalName(index)).hasSize(1);
        mvc.perform(get("/api/studies/{id}", studyId).cookie(laptop.cookie())).andExpect(status().isNotFound());
        mvc.perform(get("/api/auth/session").cookie(laptop.cookie())).andExpect(status().isUnauthorized());
        assertThat(sessions.findByPrincipalName(index)).isEmpty();
    }

    private Browser loginGuest() throws Exception {
        var response = login(csrf(null), publicId, email, password).andExpect(status().isOk()).andReturn().getResponse();
        return csrf(response.getCookie("SESSION"));
    }

    private Browser csrf(Cookie existing) throws Exception {
        var request = get("/api/auth/csrf");
        if(existing!=null) request.cookie(existing);
        var response=mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
        var cookie=response.getCookie("SESSION");
        return new Browser(cookie!=null?cookie:existing,json.readTree(response.getContentAsByteArray()).at("/data/token").asString());
    }

    private ResultActions login(Browser browser,String publicId,String email,String password) throws Exception {
        return mvc.perform(post("/api/auth/guest/login").cookie(browser.cookie()).header("X-CSRF-TOKEN",browser.token())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new GuestLoginIn(publicId,email,password))));
    }

    private record Browser(Cookie cookie,String token) {}
}
