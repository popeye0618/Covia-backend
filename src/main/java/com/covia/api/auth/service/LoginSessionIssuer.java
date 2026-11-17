package com.covia.api.auth.service;

import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.error.BizException;
import com.covia.api.user.api.UserAccountAccess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LoginSessionIssuer {

    private final UserAccountAccess users;
    private final SessionAuthenticationStrategy sessionStrategy;
    private final SecurityContextRepository contexts;

    @Transactional
    public void issue(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        LoginUserDetails principal = (LoginUserDetails) authentication.getPrincipal();
        if (!users.lockAndCheckActive(principal.getUserId())) {
            throw new BizException(AuthErrorCode.LOGIN_NOT_ALLOWED);
        }

        sessionStrategy.onAuthentication(authentication, request, response);
        // 탈퇴가 로그인 직후 잠금을 얻더라도 새 세션을 찾을 수 있도록 먼저 색인한다.
        request.getSession().setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME,
                LoginUserDetails.sessionIndex(principal.getUserId()));

        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        contexts.saveContext(context, request, response);
        SecurityContextHolder.setContext(context);
    }
}
