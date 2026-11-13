package com.covia.api.auth.service;

import com.covia.api.auth.dto.WithdrawalIn;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.repository.WithdrawalSessionCleanupTasks;
import com.covia.api.global.error.BizException;
import com.covia.api.user.api.UserWithdrawal;
import com.covia.api.user.api.withdrawal.OrganizationWorkspaceDecision;
import com.covia.api.user.api.withdrawal.WithdrawalCallback;
import com.covia.api.user.api.withdrawal.WithdrawalContext;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class WithdrawalTemplate {

    private final UserWithdrawal users;
    private final PasswordEncoder passwordEncoder;
    private final List<WithdrawalCallback> callbacks;
    private final WithdrawalSessionCleanupTasks cleanupTasks;

    @Transactional
    public void execute(Long userId, WithdrawalIn request) {
        String hash = users.lockActiveEmailPasswordHash(userId);
        if (!passwordEncoder.matches(request.password(), hash)) {
            throw new BizException(AuthErrorCode.WITHDRAWAL_PASSWORD_MISMATCH);
        }

        var decisions = request.organizationWorkspaces().stream()
                .map(item -> new OrganizationWorkspaceDecision(item.workspaceId(), item.action(), item.newOwnerUserId()))
                .toList();
        var context = new WithdrawalContext(userId, LocalDateTime.now(), decisions);

        // 모든 도메인의 검증을 마친 뒤 같은 트랜잭션에서 변경을 시작한다.
        callbacks.forEach(callback -> callback.validate(context));
        callbacks.forEach(callback -> callback.execute(context));
        users.withdraw(userId, context.withdrawnAt());
        cleanupTasks.enqueue(userId);
    }
}
