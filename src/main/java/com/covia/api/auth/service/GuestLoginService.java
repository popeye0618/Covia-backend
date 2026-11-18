package com.covia.api.auth.service;

import com.covia.api.auth.dto.GuestLoginIn;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.security.GuestAuthenticationToken;
import com.covia.api.global.error.BizException;
import com.covia.api.study.api.login.GuestLoginQuery;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class GuestLoginService {

    private final GuestLoginQuery guestLoginQuery;
    private final AuthenticationManager authenticationManager;
    private final GuestLoginSessionIssuer guestLoginSessionIssuer;

    public void login(GuestLoginIn input, HttpServletRequest request, HttpServletResponse response) {
        LoginGuard.requireLoggedOut();

        Long studyId = guestLoginQuery.findStudyIdByPublicId(input.studyPublicId())
                .orElseThrow(() -> new BizException(AuthErrorCode.INVALID_CREDENTIALS));

        Authentication authentication;

        try {
            // 비밀번호 확인은 스터디 잠금을 잡기 전에 끝낸다.
            authentication = authenticationManager.authenticate(
                    GuestAuthenticationToken.unauthenticated(studyId, input.email(), input.password())
            );
        } catch (BadCredentialsException ex) {
            throw new BizException(AuthErrorCode.INVALID_CREDENTIALS);
        }

        try {
            // 별도 Bean의 트랜잭션 안에서 상태 재검사와 세션 발급을 묶는다.
            guestLoginSessionIssuer.issue(authentication, request, response);
        } catch (RuntimeException failure) {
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

}
