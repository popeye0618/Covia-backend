package com.covia.api.auth.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.support.AuthWebTestConfig;
import com.covia.api.user.api.login.UserLoginQuery;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(AuthWebTestConfig.class)
class AuthControllerTest {

    private static final String EMAIL = "member@example.com";
    private static final String PASSWORD = "Password123!";
    private static final JsonMapper JSON = new JsonMapper();

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private UserLoginQuery userLoginQuery;

    private MockMvc mvc;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        session = new MockHttpSession();
    }

    @ParameterizedTest
    @ValueSource(strings = {"USER", "ADMIN"})
    void loginPersistsIdentityAndRoleForSubsequentRequestsWithoutCredentials(String role) throws Exception {
        account(EMAIL, PASSWORD, role, true);

        login(EMAIL, PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andExpect(jsonPath("$.data").doesNotExist());

        mvc.perform(get("/api/auth/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(42))
                .andExpect(jsonPath("$.data.email").value(EMAIL))
                .andExpect(jsonPath("$.data.authorities[0]").value("ROLE_" + role))
                .andExpect(jsonPath("$.data.authorities.length()").value(1))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist());
        var saved = (SecurityContext) session.getAttribute(
                HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThat(saved.getAuthentication().isAuthenticated()).isTrue();
        assertThat(saved.getAuthentication().getCredentials()).isNull();
        assertThat(((LoginUserDetails) saved.getAuthentication().getPrincipal()).getPassword()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void loginNormalizesEmailAndPreservesPasswordWhitespace() throws Exception {
        account(EMAIL, " secret123! ", "USER", true);

        login("  MEMBER@Example.com  ", " secret123! ").andExpect(status().isOk());

        verify(userLoginQuery).findByEmail(EMAIL);
    }

    @Test
    void loginRotatesTheSessionIdAndPreservesExistingSessionAttributes() throws Exception {
        account(EMAIL, PASSWORD, "USER", true);
        session.setAttribute("inviteCode", "study-invitation");
        String originalId = session.getId();

        login(EMAIL, PASSWORD).andExpect(status().isOk());

        assertThat(session.getId()).isNotEqualTo(originalId);
        assertThat(session.getAttribute("inviteCode")).isEqualTo("study-invitation");
    }

    @Test
    void loginInvalidatesTheOldCsrfTokenAndLogoutAcceptsANewToken() throws Exception {
        account(EMAIL, PASSWORD, "USER", true);
        CsrfToken oldToken = csrfToken();
        mvc.perform(post("/api/auth/login").session(session)
                        .header(oldToken.getHeaderName(), oldToken.getToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body(EMAIL, PASSWORD)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/auth/logout").session(session)
                        .header(oldToken.getHeaderName(), oldToken.getToken()))
                .andExpect(status().isForbidden());
        assertThat(session.isInvalid()).isFalse();

        CsrfToken newToken = csrfToken();
        mvc.perform(post("/api/auth/logout").session(session)
                        .header(newToken.getHeaderName(), newToken.getToken()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().encoding("UTF-8"))
                .andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andExpect(jsonPath("$.message").value("요청이 성공했습니다."))
                .andExpect(header().doesNotExist("Location"));
        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/api/auth/session")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unknownEmailAndWrongPasswordReturnTheSameCredentialsError(boolean accountExists) throws Exception {
        if (accountExists) {
            account(EMAIL, PASSWORD, "USER", true);
        } else {
            when(userLoginQuery.findByEmail(EMAIL)).thenReturn(Optional.empty());
        }
        String originalId = session.getId();

        login(EMAIL, "wrong-password").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_ERR-008"))
                .andExpect(jsonPath("$.message").value("이메일 또는 비밀번호가 올바르지 않습니다."))
                .andExpect(jsonPath("$.data").doesNotExist());

        assertThat(session.getId()).isEqualTo(originalId);
        assertThat(session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)).isNull();
        mvc.perform(get("/api/auth/session").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void disabledAccountIsDeniedEvenWithTheCorrectPassword() throws Exception {
        account(EMAIL, PASSWORD, "ADMIN", false);

        login(EMAIL, PASSWORD).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("AUTH_ERR-009"));

        mvc.perform(get("/api/auth/session").session(session)).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @MethodSource("invalidInputs")
    void invalidLoginInputIsRejectedBeforeLookingUpAnAccount(String email, String password) throws Exception {
        login(email, password).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COM_ERR-001"));

        verifyNoInteractions(userLoginQuery);
    }

    @Test
    void loginDoesNotApplySignupPasswordComplexityRules() throws Exception {
        String password = "x";
        account(EMAIL, password, "USER", true);

        login(EMAIL, password).andExpect(status().isOk());
    }

    @Test
    void loginAcceptsTheEmailAndPasswordMaximumLengths() throws Exception {
        String email = emailOfLength(255);
        String password = "a".repeat(72);
        account(email, password, "USER", true);

        login(email, password).andExpect(status().isOk());

        verify(userLoginQuery).findByEmail(email);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"invalid-csrf-token"})
    void loginRejectsMissingOrInvalidCsrfBeforeAuthentication(String token) throws Exception {
        var request = post("/api/auth/login").session(session)
                .contentType(MediaType.APPLICATION_JSON).content(body(EMAIL, PASSWORD));
        if (token != null) {
            request.header("X-CSRF-TOKEN", token);
        }
        mvc.perform(request).andExpect(status().isForbidden());

        verifyNoInteractions(userLoginQuery);
    }

    @Test
    void logoutWithoutCsrfDoesNotInvalidateAnAuthenticatedSession() throws Exception {
        account(EMAIL, PASSWORD, "USER", true);
        login(EMAIL, PASSWORD).andExpect(status().isOk());

        mvc.perform(post("/api/auth/logout").session(session)).andExpect(status().isForbidden());

        assertThat(session.isInvalid()).isFalse();
        mvc.perform(get("/api/auth/session").session(session)).andExpect(status().isOk());
    }

    @Test
    void getRequestDoesNotLogOutTheUser() throws Exception {
        account(EMAIL, PASSWORD, "USER", true);
        login(EMAIL, PASSWORD).andExpect(status().isOk());

        mvc.perform(get("/api/auth/logout").session(session));

        assertThat(session.isInvalid()).isFalse();
        mvc.perform(get("/api/auth/session").session(session)).andExpect(status().isOk());
    }

    @Test
    void anonymousLogoutWithCsrfIsSuccessful() throws Exception {
        CsrfToken token = csrfToken();

        mvc.perform(post("/api/auth/logout").session(session).header(token.getHeaderName(), token.getToken()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("COM_SUC-001"));

        assertThat(session.isInvalid()).isTrue();
        verifyNoInteractions(userLoginQuery);
    }

    @Test
    void anonymousSessionLookupReturnsUnauthorizedWithoutRedirect() throws Exception {
        mvc.perform(get("/api/auth/session"))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"));

        verifyNoInteractions(userLoginQuery);
    }

    private void account(String email, String password, String role, boolean allowed) {
        when(userLoginQuery.findByEmail(email)).thenReturn(Optional.of(
                new LoginAccount(42L, email, passwordEncoder.encode(password), role, allowed)));
    }

    private ResultActions login(String email, String password) throws Exception {
        CsrfToken token = csrfToken();
        return mvc.perform(post("/api/auth/login").session(session)
                .with(request -> {
                    request.setRequestedSessionId(session.getId());
                    request.setRequestedSessionIdValid(true);
                    return request;
                })
                .header(token.getHeaderName(), token.getToken())
                .contentType(MediaType.APPLICATION_JSON).content(body(email, password)));
    }

    private CsrfToken csrfToken() throws Exception {
        return (CsrfToken) mvc.perform(get("/api/auth/csrf").session(session))
                .andExpect(status().isOk()).andReturn().getRequest().getAttribute(CsrfToken.class.getName());
    }

    private static String body(String email, String password) {
        return JSON.createObjectNode().put("email", email).put("password", password).toString();
    }

    private static String emailOfLength(int length) {
        return "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "."
                + "d".repeat(length - 197) + ".com";
    }

    private static Stream<Arguments> invalidInputs() {
        return Stream.concat(
                Stream.of(null, "", "  ", "invalid", emailOfLength(256))
                        .map(email -> Arguments.of(email, PASSWORD)),
                Stream.of(null, "", " \t\n ", "x".repeat(73))
                        .map(password -> Arguments.of(EMAIL, password))
        );
    }
}
