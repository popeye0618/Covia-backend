package com.covia.api.auth.controller;

import com.covia.api.auth.dto.SignupIn;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.security.SecurityConfig;
import com.covia.api.auth.security.AuthLogoutSuccessHandler;
import com.covia.api.auth.service.LoginService;
import com.covia.api.auth.service.SignupService;
import com.covia.api.auth.service.SignupVerificationService;
import com.covia.api.global.error.BizException;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.global.error.GlobalExceptionHandler;
import com.covia.api.user.error.UserErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(SignupControllerTest.WebConfig.class)
class SignupControllerTest {

    @MockitoBean
    private com.covia.api.auth.security.GuestAuthenticationProvider guestAuthenticationProvider;

    @MockitoBean
    private com.covia.api.study.api.login.GuestSessionAccess guestSessionAccess;

    private static final String SIGNUP = "/api/auth/signup";
    private static final String REQUEST_CODE = SIGNUP + "/email/code";
    private static final String VERIFY_CODE = SIGNUP + "/email/verify";
    private static final String EMAIL = "member@example.com";
    private static final JsonMapper JSON = new JsonMapper();
    private static final String SIGNUP_BODY = """
            {"email":"member@example.com","password":"password123!","displayName":"회원"}
            """;

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private SignupService signupService;

    @MockitoBean
    private SignupVerificationService verificationService;

    @MockitoBean
    private LoginService loginService;

    @MockitoBean
    private UserDetailsService userDetailsService;

    @MockitoBean
    private AuthLogoutSuccessHandler logoutSuccessHandler;

    private MockMvc mvc;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        session = new MockHttpSession();
    }

    @Test
    void anonymousCodeRequestUsesTheCurrentSessionAndNormalizesEmail() throws Exception {
        mvc.perform(jsonPost(REQUEST_CODE, codeBody("  MEMBER@Example.com  ", null)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andExpect(jsonPath("$.data").doesNotExist());

        verify(verificationService).requestCode(session.getId(), EMAIL);
        verifyNoInteractions(signupService);
    }

    @Test
    void anonymousVerificationPreservesLeadingZeroAndUsesTheCurrentSession() throws Exception {
        mvc.perform(jsonPost(VERIFY_CODE, codeBody("  MEMBER@Example.com  ", "012345")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("COM_SUC-001"));

        verify(verificationService).verifyCode(session.getId(), EMAIL, "012345");
        verifyNoInteractions(signupService);
    }

    @Test
    void anonymousSignupPassesTheSessionToTheVerificationAwareService() throws Exception {
        mvc.perform(jsonPost(SIGNUP, SIGNUP_BODY).with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("COM_SUC-002"))
                .andExpect(jsonPath("$.data").doesNotExist());

        verify(signupService).signup(session.getId(), new SignupIn(EMAIL, "password123!", "회원"));
    }

    @Test
    void csrfEndpointProvidesATokenUsableByTheSameAnonymousSession() throws Exception {
        var result = mvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.headerName").value("X-CSRF-TOKEN"))
                .andReturn();
        var token = (CsrfToken) result.getRequest().getAttribute(CsrfToken.class.getName());
        var csrfSession = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(csrfSession).isNotNull();

        mvc.perform(post(REQUEST_CODE).session(csrfSession)
                        .header(token.getHeaderName(), token.getToken())
                        .contentType(MediaType.APPLICATION_JSON).content(codeBody(EMAIL, null)))
                .andExpect(status().isOk());

        verify(verificationService).requestCode(csrfSession.getId(), EMAIL);
    }

    @ParameterizedTest
    @MethodSource("signupRequests")
    void publicPostEndpointsStillRejectMissingCsrfTokens(String path, String body) throws Exception {
        mvc.perform(jsonPost(path, body)).andExpect(status().isForbidden());

        verifyNoInteractions(signupService, verificationService);
    }

    @ParameterizedTest
    @MethodSource("signupRequests")
    void publicPostEndpointsRejectInvalidCsrfTokens(String path, String body) throws Exception {
        mvc.perform(jsonPost(path, body).with(csrf().useInvalidToken()))
                .andExpect(status().isForbidden());

        verifyNoInteractions(signupService, verificationService);
    }

    @ParameterizedTest
    @MethodSource("signupRequests")
    void anonymousAccessIsLimitedToTheConfiguredHttpMethod(String path, String ignored) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized());

        verifyNoInteractions(signupService, verificationService);
    }

    @ParameterizedTest
    @MethodSource("invalidEmailRequests")
    void codeEndpointsRejectInvalidEmailsBeforeCallingTheService(String path, String email) throws Exception {
        mvc.perform(jsonPost(path, codeBody(email, "012345")).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COM_ERR-001"));

        verifyNoInteractions(signupService, verificationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {REQUEST_CODE, VERIFY_CODE})
    void codeEndpointsAcceptThe255CharacterEmailBoundary(String path) throws Exception {
        String email = emailOfLength(255);

        mvc.perform(jsonPost(path, codeBody(email, "012345")).with(csrf()))
                .andExpect(status().isOk());

        if (path.equals(REQUEST_CODE)) {
            verify(verificationService).requestCode(session.getId(), email);
        } else {
            verify(verificationService).verifyCode(session.getId(), email, "012345");
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "12345", "1234567", "12a456", "１２３４５６", "١٢٣٤٥٦", " 123456", "123456 ", "123\n456"})
    void verificationRequiresExactlySixAsciiDigits(String code) throws Exception {
        mvc.perform(jsonPost(VERIFY_CODE, codeBody(EMAIL, code)).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COM_ERR-001"));

        verifyNoInteractions(signupService, verificationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "{}"})
    void missingOrMalformedVerificationBodyDoesNotReachTheService(String body) throws Exception {
        mvc.perform(jsonPost(VERIFY_CODE, body).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COM_ERR-001"));

        verifyNoInteractions(signupService, verificationService);
    }

    @Test
    void movedSignupEndpointStillValidatesTheSignupPayload() throws Exception {
        mvc.perform(jsonPost(SIGNUP, """
                        {"email":"member@example.com","password":"short","displayName":"회원"}
                        """).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COM_ERR-001"));

        verifyNoInteractions(signupService, verificationService);
    }

    @ParameterizedTest
    @MethodSource("businessErrors")
    void businessFailuresKeepTheirHttpStatusAndApiErrorCode(
            String path, ErrorCode error, int httpStatus, String apiCode
    ) throws Exception {
        var failure = new BizException(error);
        String body;
        if (path.equals(REQUEST_CODE)) {
            doThrow(failure).when(verificationService).requestCode(anyString(), anyString());
            body = codeBody(EMAIL, null);
        } else if (path.equals(VERIFY_CODE)) {
            doThrow(failure).when(verificationService).verifyCode(anyString(), anyString(), anyString());
            body = codeBody(EMAIL, "012345");
        } else {
            doThrow(failure).when(signupService).signup(anyString(), any(SignupIn.class));
            body = SIGNUP_BODY;
        }

        mvc.perform(jsonPost(path, body).with(csrf()))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(apiCode))
                .andExpect(jsonPath("$.message").value(error.getDefaultMessage()))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    private MockHttpServletRequestBuilder jsonPost(String path, String body) {
        return post(path).session(session).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String codeBody(String email, String code) {
        return JSON.createObjectNode().put("email", email).put("code", code).toString();
    }

    private static Stream<Arguments> signupRequests() {
        return Stream.of(
                Arguments.of(SIGNUP, SIGNUP_BODY),
                Arguments.of(REQUEST_CODE, codeBody(EMAIL, null)),
                Arguments.of(VERIFY_CODE, codeBody(EMAIL, "012345"))
        );
    }

    private static Stream<Arguments> invalidEmailRequests() {
        return Stream.of(REQUEST_CODE, VERIFY_CODE).flatMap(path ->
                Stream.of(null, "", " \t ", "invalid-email", "a..b@example.com", emailOfLength(256))
                        .map(email -> Arguments.of(path, email)));
    }

    private static String emailOfLength(int length) {
        return "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "."
                + "d".repeat(length - 197) + ".com";
    }

    private static Stream<Arguments> businessErrors() {
        return Stream.of(
                Arguments.of(REQUEST_CODE, AuthErrorCode.EMAIL_ALREADY_AUTHENTICATED, 409, "AUTH_ERR-002"),
                Arguments.of(REQUEST_CODE, AuthErrorCode.RESEND_COOLDOWN, 429, "AUTH_ERR-003"),
                Arguments.of(VERIFY_CODE, AuthErrorCode.CODE_EXPIRED, 400, "AUTH_ERR-004"),
                Arguments.of(VERIFY_CODE, AuthErrorCode.CODE_MISMATCH, 400, "AUTH_ERR-005"),
                Arguments.of(VERIFY_CODE, AuthErrorCode.TOO_MANY_ATTEMPTS, 429, "AUTH_ERR-006"),
                Arguments.of(SIGNUP, AuthErrorCode.EMAIL_NOT_AUTHENTICATED, 400, "AUTH_ERR-007"),
                Arguments.of(SIGNUP, UserErrorCode.EMAIL_ALREADY_REGISTERED, 409, "USER_ERR-003")
        );
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SignupController.class, AuthController.class, SecurityConfig.class, GlobalExceptionHandler.class})
    static class WebConfig {
    }
}
