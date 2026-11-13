package com.covia.api.auth.service;

import com.covia.api.auth.repository.WithdrawalSessionCleanupTasks;
import com.covia.api.auth.security.LoginUserDetails;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalSessionCleanupService {

    private final FindByIndexNameSessionRepository<?> sessions;
    private final WithdrawalSessionCleanupTasks tasks;

    public void clean(Long userId) {
        try {
            String index = LoginUserDetails.sessionIndex(userId);
            sessions.findByPrincipalName(index).keySet().forEach(sessions::deleteById);
            tasks.complete(userId);
        } catch (RuntimeException ex) {
            log.warn("탈퇴 회원 세션 정리 실패: userId={}", userId, ex);
            try {
                tasks.retryLater(userId);
            } catch (RuntimeException dbFailure) {
                log.warn("탈퇴 회원 세션 재시도 시간 변경 실패: userId={}", userId, dbFailure);
            }
        }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void retryPending() {
        tasks.findDue().forEach(this::clean);
    }
}
