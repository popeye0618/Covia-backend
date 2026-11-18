package com.covia.api.auth.service;

import com.covia.api.auth.dto.GuestLoginIn;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.security.GuestPrincipal;
import com.covia.api.global.error.BizException;
import com.covia.api.study.api.login.GuestLoginQuery;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GuestLoginServiceTest {
    private final GuestLoginQuery query = mock(GuestLoginQuery.class);
    private final AuthenticationManager manager = mock(AuthenticationManager.class);
    private final GuestLoginSessionIssuer issuer = mock(GuestLoginSessionIssuer.class);
    private final GuestLoginService service = new GuestLoginService(query, manager, issuer);
    private final GuestLoginIn input = new GuestLoginIn("a".repeat(32), "guest@example.test", "password");
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @BeforeEach
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private Authentication authenticateSuccessfully() {
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                new GuestPrincipal(42L, 10L, 100L), null,
                List.of(new SimpleGrantedAuthority("ROLE_GUEST")));
        when(query.findStudyIdByPublicId(input.studyPublicId())).thenReturn(Optional.of(10L));
        when(manager.authenticate(any())).thenReturn(authentication);
        return authentication;
    }

    @Test
    void failedIssuanceDiscardsPartiallyPublishedAuthentication() {
        var authentication = authenticateSuccessfully();
        var session = request.getSession();
        var failure = new IllegalStateException("Redis write failed");
        doAnswer(invocation -> {
            SecurityContextHolder.getContext().setAuthentication(authentication);
            session.setAttribute("partial", true);
            throw failure;
        }).when(issuer).issue(authentication, request, response);

        assertThatThrownBy(() -> service.login(input, request, response)).isSameAs(failure);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThatThrownBy(() -> session.getAttribute("partial")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cleanupFailureDoesNotReplaceTheOriginalIssuanceFailure() {
        var authentication = authenticateSuccessfully();
        var failingRequest = mock(HttpServletRequest.class);
        var session = mock(HttpSession.class);
        var failure = new IllegalStateException("issuance failed");
        var cleanupFailure = new IllegalStateException("cleanup failed");
        when(failingRequest.getSession(false)).thenReturn(session);
        doThrow(cleanupFailure).when(session).invalidate();
        doThrow(failure).when(issuer).issue(authentication, failingRequest, response);

        assertThatThrownBy(() -> service.login(input, failingRequest, response)).isSameAs(failure);
        assertThat(failure.getSuppressed()).containsExactly(cleanupFailure);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_USER", "ROLE_GUEST"})
    void existingAuthenticationRequiresLogoutBeforeAnotherLogin(String role) {
        var previous = UsernamePasswordAuthenticationToken.authenticated(
                "existing", null, List.of(new SimpleGrantedAuthority(role)));
        SecurityContextHolder.getContext().setAuthentication(previous);

        assertThatThrownBy(() -> service.login(input, request, response))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(AuthErrorCode.ALREADY_LOGGED_IN));
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(previous);
        verifyNoInteractions(query, manager, issuer);
    }

    @Test
    void anonymousAuthenticationDoesNotBlockLogin() {
        var authentication = authenticateSuccessfully();
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));

        service.login(input, request, response);

        verify(issuer).issue(authentication, request, response);
    }
}
