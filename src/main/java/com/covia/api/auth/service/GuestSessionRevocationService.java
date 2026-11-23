package com.covia.api.auth.service;

import com.covia.api.auth.security.GuestPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class GuestSessionRevocationService {
    private final FindByIndexNameSessionRepository<?> sessions;

    public void revoke(GuestPrincipal guest, HttpServletRequest request) {
        // 멤버십의 LEFT 커밋 후 호출한다. 다른 기기의 요청도 DB에서 자격을 다시 확인한다.
        SecurityContextHolder.clearContext();
        try {
            var current = request.getSession(false);
            if (current != null) {
                current.invalidate();
            }
        } catch (RuntimeException ex) {
            log.warn("나간 게스트의 현재 세션 무효화 실패: guestId={}", guest.guestId(), ex);
        }
        try {
            sessions.findByPrincipalName(guest.getName()).keySet().forEach(sessions::deleteById);
        } catch (RuntimeException ex) {
            log.warn("나간 게스트의 세션 회수 실패: guestId={}", guest.guestId(), ex);
        }
    }
}
