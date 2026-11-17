package com.covia.api.auth.service;

import com.covia.api.auth.dto.SignupIn;
import com.covia.api.user.api.UserRegistration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class SignupService {

    private final UserRegistration userRegistration;
    private final PasswordEncoder passwordEncoder;
    private final SignupVerificationService signupVerificationService;

    public void signup(String sessionId, SignupIn signupIn) {
        signupVerificationService.requireVerified(sessionId, signupIn.email());

        String passwordHash = passwordEncoder.encode(signupIn.password());

        Long userId = userRegistration.registerEmail(
                signupIn.email(),
                passwordHash,
                signupIn.displayName()
        );

        clearVerifiedSafely(sessionId, signupIn.email(), userId);
    }

    private void clearVerifiedSafely(String sessionId, String email, Long userId) {
        try {
            signupVerificationService.clearVerified(sessionId, email);
        } catch (DataAccessException e) {
            log.warn("회원가입 완료 후 Redis 인증 기록 정리에 실패했습니다. userId={}", userId, e);
        }
    }
}
