package com.covia.api.auth.service;

import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.user.api.login.dto.LoginAccount;
import com.covia.api.global.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import com.covia.api.user.api.UserAccountAccess;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationException;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LoginServiceTest {

    @Mock
    private AuthenticationManager authenticationManager;

    @Mock
    private SessionAuthenticationStrategy sessionStrategy;

    @Mock
    private SecurityContextRepository contextRepository;

    @Mock
    private UserAccountAccess users;

    private LoginService service;

    @BeforeEach
    void setUp() {
        service = new LoginService(authenticationManager, new LoginSessionIssuer(users, sessionStrategy, contextRepository));
    }

    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @BeforeEach
    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void successfulLoginAuthenticatesBeforeRotatingSessionAndPersistingANewContext() {
        var authenticated = authenticatedUser();
        when(users.lockAndCheckActive(42L)).thenReturn(true);
        var previousContext = SecurityContextHolder.getContext();
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);

        service.login("member@example.com", " raw password ", request, response);

        var submitted = ArgumentCaptor.forClass(Authentication.class);
        var saved = ArgumentCaptor.forClass(SecurityContext.class);
        var order = inOrder(authenticationManager, sessionStrategy, contextRepository);
        order.verify(authenticationManager).authenticate(submitted.capture());
        order.verify(sessionStrategy).onAuthentication(authenticated, request, response);
        order.verify(contextRepository).saveContext(saved.capture(), same(request), same(response));
        assertThat(submitted.getValue().isAuthenticated()).isFalse();
        assertThat(submitted.getValue().getPrincipal()).isEqualTo("member@example.com");
        assertThat(submitted.getValue().getCredentials()).isEqualTo(" raw password ");
        assertThat(saved.getValue()).isSameAs(SecurityContextHolder.getContext()).isNotSameAs(previousContext);
        assertThat(saved.getValue().getAuthentication()).isSameAs(authenticated);
        assertThat(previousContext.getAuthentication()).isNull();
    }

    @ParameterizedTest
    @MethodSource("authenticationFailures")
    void rejectedAuthenticationHasTheExpectedBusinessErrorAndDoesNotCreateASession(
            AuthenticationException failure, AuthErrorCode expected
    ) {
        when(authenticationManager.authenticate(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.login("member@example.com", "password", request, response))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(expected));

        verifyNoInteractions(sessionStrategy, contextRepository);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void authenticationInfrastructureFailureIsNotMisreportedAsWrongCredentials() {
        var failure = new AuthenticationServiceException("Account lookup unavailable");
        when(authenticationManager.authenticate(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.login("member@example.com", "password", request, response))
                .isSameAs(failure);

        verifyNoInteractions(sessionStrategy, contextRepository);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void failedSessionStrategyDoesNotInstallOrPersistAuthentication() {
        var authenticated = authenticatedUser();
        when(users.lockAndCheckActive(42L)).thenReturn(true);
        var failure = new SessionAuthenticationException("Session rejected");
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);
        doThrow(failure).when(sessionStrategy).onAuthentication(authenticated, request, response);

        assertThatThrownBy(() -> service.login("member@example.com", "password", request, response))
                .isSameAs(failure);

        verifyNoInteractions(contextRepository);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void failedSessionWriteDiscardsPartiallyPublishedAuthentication() {
        var authenticated = authenticatedUser();
        var session = request.getSession();
        when(authenticationManager.authenticate(any())).thenReturn(authenticated);
        when(users.lockAndCheckActive(42L)).thenReturn(true);
        doThrow(new IllegalStateException("Redis write failed"))
                .when(contextRepository).saveContext(any(), same(request), same(response));

        assertThatThrownBy(() -> service.login("member@example.com", "password", request, response))
                .hasMessage("Redis write failed");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThatThrownBy(() -> session.getAttribute("x")).isInstanceOf(IllegalStateException.class);
    }

    private static Authentication authenticatedUser() {
        return UsernamePasswordAuthenticationToken.authenticated(
                new LoginUserDetails(new LoginAccount(42L, "member@example.com", null, "USER", true)), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    private static Stream<Arguments> authenticationFailures() {
        return Stream.of(
                Arguments.of(new BadCredentialsException("bad credentials"), AuthErrorCode.INVALID_CREDENTIALS),
                Arguments.of(new DisabledException("disabled"), AuthErrorCode.LOGIN_NOT_ALLOWED)
        );
    }
}
