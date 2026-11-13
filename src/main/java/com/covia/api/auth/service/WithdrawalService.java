package com.covia.api.auth.service;

import com.covia.api.auth.dto.WithdrawalIn;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class WithdrawalService {

    private final WithdrawalTemplate withdrawalTemplate;
    private final WithdrawalSessionCleanupService sessionCleanup;

    public void withdraw(Long userId, WithdrawalIn request) {
        withdrawalTemplate.execute(userId, request);
        // DB 커밋이 끝난 뒤 Redis에 접근한다. 정리 실패 시 DB에 남긴 작업으로 재시도한다.
        sessionCleanup.clean(userId);
    }
}
