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
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class LoginService {

    private final AuthenticationManager authenticationManager;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final SecurityContextRepository securityContextRepository;

    public void login(String email, String password, HttpServletRequest request, HttpServletResponse response) {
        Authentication authentication = authenticate(email, password);

        // 기존 세션 ID 변경 + 기존 CSRF 토큰 정리
        sessionAuthenticationStrategy.onAuthentication(
                authentication, request, response
        );

        // 인증정보를 담을 컨텍스트 생성
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);

        // 현재 요청에서 인증정보 사용
        SecurityContextHolder.setContext(context);

        // 인증정보를 세션에 저장
        securityContextRepository.saveContext(context, request, response);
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
