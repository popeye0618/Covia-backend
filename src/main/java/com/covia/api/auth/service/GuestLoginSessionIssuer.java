package com.covia.api.auth.service;

import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.security.GuestPrincipal;
import com.covia.api.global.error.BizException;
import com.covia.api.study.api.login.GuestSessionAccess;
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
public class GuestLoginSessionIssuer {

    private final GuestSessionAccess guestSessionAccess;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final SecurityContextRepository securityContextRepository;

    @Transactional
    public void issue(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        if (!authentication.isAuthenticated() || !(authentication.getPrincipal() instanceof GuestPrincipal principal)) {
            throw new IllegalArgumentException("인증된 게스트가 필요합니다.");
        }

        // 비밀번호 확인 뒤 삭제·강퇴가 발생했는지, 같은 스터디 잠금을 잡고 다시 확인한다.
        if (!guestSessionAccess.lockAndCheckActive(principal.studyId(), principal.guestId(), principal.memberId())) {
            throw new BizException(AuthErrorCode.LOGIN_NOT_ALLOWED);
        }

        sessionAuthenticationStrategy.onAuthentication(authentication, request, response);

        // 삭제 시 guest:<id>로 세션을 찾을 수 있도록 잠금 해제 전에 인덱스를 저장한다.
        request.getSession().setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, principal.getName());

        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);

        // Repository는 다음 요청을 위한 저장, Holder는 현재 요청에서 사용할 인증 정보다.
        securityContextRepository.saveContext(context, request, response);
        SecurityContextHolder.setContext(context);
    }
}
