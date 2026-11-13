package com.covia.api.auth.service;

import com.covia.api.auth.dto.SignupIn;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.global.error.BizException;
import com.covia.api.user.error.UserErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SignupServiceTest {

    private static final String SESSION = "signup-session";
    private static final SignupIn INPUT = new SignupIn("member@example.com", "password123!", "회원");
    private static final String PASSWORD_HASH = "{bcrypt}stored-password-hash";

    @Mock
    private SignupPersistenceService signupPersistenceService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private SignupVerificationService verificationService;

    @InjectMocks
    private SignupService service;

    @Test
    void signupChecksVerificationBeforeRegistrationAndClearsItOnlyAfterSuccess() {
        when(passwordEncoder.encode(INPUT.password())).thenReturn(PASSWORD_HASH);

        service.signup(SESSION, INPUT);

        var order = inOrder(verificationService, passwordEncoder, signupPersistenceService);
        order.verify(verificationService).requireVerified(SESSION, INPUT.email());
        order.verify(passwordEncoder).encode(INPUT.password());
        order.verify(signupPersistenceService).register(INPUT.email(), PASSWORD_HASH, INPUT.displayName());
        order.verify(verificationService).clearVerified(SESSION, INPUT.email());
        order.verifyNoMoreInteractions();
    }

    @Test
    void unverifiedSignupDoesNotHashPasswordOrCreateUser() {
        var failure = new BizException(AuthErrorCode.EMAIL_NOT_AUTHENTICATED);
        doThrow(failure).when(verificationService).requireVerified(SESSION, INPUT.email());

        assertThatThrownBy(() -> service.signup(SESSION, INPUT)).isSameAs(failure);

        verifyNoInteractions(passwordEncoder, signupPersistenceService);
        verify(verificationService, never()).clearVerified(SESSION, INPUT.email());
    }

    @Test
    void passwordEncodingFailurePreservesVerificationForRetry() {
        var failure = new IllegalStateException("Password encoder unavailable");
        when(passwordEncoder.encode(INPUT.password())).thenThrow(failure);

        assertThatThrownBy(() -> service.signup(SESSION, INPUT)).isSameAs(failure);

        verifyNoInteractions(signupPersistenceService);
        verify(verificationService, never()).clearVerified(SESSION, INPUT.email());
    }

    @ParameterizedTest
    @MethodSource("registrationFailures")
    void registrationFailurePreservesVerificationForRetry(RuntimeException failure) {
        when(passwordEncoder.encode(INPUT.password())).thenReturn(PASSWORD_HASH);
        when(signupPersistenceService.register(INPUT.email(), PASSWORD_HASH, INPUT.displayName()))
                .thenThrow(failure);

        assertThatThrownBy(() -> service.signup(SESSION, INPUT)).isSameAs(failure);

        verify(verificationService, never()).clearVerified(SESSION, INPUT.email());
    }

    @Test
    void verificationCleanupFailureDoesNotFailCommittedSignup() {
        when(passwordEncoder.encode(INPUT.password())).thenReturn(PASSWORD_HASH);
        when(signupPersistenceService.register(INPUT.email(), PASSWORD_HASH, INPUT.displayName()))
                .thenReturn(1L);
        doThrow(new DataAccessResourceFailureException("Redis unavailable"))
                .when(verificationService).clearVerified(SESSION, INPUT.email());

        assertThatCode(() -> service.signup(SESSION, INPUT)).doesNotThrowAnyException();

        var order = inOrder(signupPersistenceService, verificationService);
        order.verify(verificationService).requireVerified(SESSION, INPUT.email());
        order.verify(signupPersistenceService)
                .register(INPUT.email(), PASSWORD_HASH, INPUT.displayName());
        order.verify(verificationService).clearVerified(SESSION, INPUT.email());
        order.verifyNoMoreInteractions();
    }

    private static Stream<RuntimeException> registrationFailures() {
        return Stream.of(
                new BizException(UserErrorCode.EMAIL_ALREADY_REGISTERED),
                new DataAccessResourceFailureException("Database unavailable")
        );
    }
}
