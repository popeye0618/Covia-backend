package com.covia.api.auth.service;

import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.global.error.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class LoginService {

    private final AuthenticationManager authenticationManager;
    private final LoginSessionIssuer sessionIssuer;

    public void login(String email, String password, HttpServletRequest request, HttpServletResponse response) {
        LoginGuard.requireLoggedOut();
        Authentication authentication = authenticate(email, password);

        try {
            // 비밀번호 검증은 잠금 밖에서, 세션 발급만 회원 행 잠금 안에서 처리한다.
            sessionIssuer.issue(authentication, request, response);
        } catch (RuntimeException failure) {
            // Redis에 일부 속성만 기록됐거나 DB 커밋에 실패하면 로그인 세션을 폐기한다.
            SecurityContextHolder.clearContext();
            try {
                var session = request.getSession(false);
                if (session != null) {
                    session.invalidate();
                }
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private Authentication authenticate(String email, String password) {
        try {
            return authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(email, password)
            );
        } catch (BadCredentialsException ex) {
            throw new BizException(AuthErrorCode.INVALID_CREDENTIALS);
        } catch (DisabledException ex) {
            throw new BizException(AuthErrorCode.LOGIN_NOT_ALLOWED);
        }
    }
}
