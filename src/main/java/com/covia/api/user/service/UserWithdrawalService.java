package com.covia.api.user.service;

import com.covia.api.global.error.BizException;
import com.covia.api.user.api.UserWithdrawal;
import com.covia.api.user.entity.AuthIdentity;
import com.covia.api.user.entity.User;
import com.covia.api.user.enums.AuthIdentityStatus;
import com.covia.api.user.enums.Provider;
import com.covia.api.user.enums.UserStatus;
import com.covia.api.user.error.UserErrorCode;
import com.covia.api.user.repository.AuthIdentityRepository;
import com.covia.api.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class UserWithdrawalService implements UserWithdrawal {

    private final UserRepository userRepository;
    private final AuthIdentityRepository authIdentityRepository;

    @Override
    public String lockActiveEmailPasswordHash(Long userId) {
        User user = requireActiveUserForUpdate(userId);

        List<AuthIdentity> identities = authIdentityRepository.findAllByUserIdForUpdate(user.getId());

        AuthIdentity emailIdentity = identities.stream()
                .filter(identity ->
                        identity.getProvider() == Provider.EMAIL)
                .filter(identity ->
                        identity.getStatus() == AuthIdentityStatus.ACTIVE)
                .findFirst()
                .orElseThrow(() ->
                        new BizException(
                                UserErrorCode.EMAIL_IDENTITY_NOT_AVAILABLE
                        )
                );

        String passwordHash = emailIdentity.getPasswordHash();

        if (passwordHash == null || passwordHash.isBlank()) {
            throw new BizException(
                    UserErrorCode.EMAIL_IDENTITY_NOT_AVAILABLE
            );
        }

        return passwordHash;
    }

    @Override
    public void withdraw(Long userId, LocalDateTime withdrawnAt) {
        User user = requireActiveUserForUpdate(userId);

        // 회원에 연결된 인증 정보도 변경 전에 잠근다.
        authIdentityRepository.findAllByUserIdForUpdate(user.getId());

        user.withdraw(withdrawnAt);
    }

    private User requireActiveUserForUpdate(Long userId) {
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new BizException(UserErrorCode.USER_NOT_FOUND));

        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BizException(UserErrorCode.USER_NOT_ACTIVE);
        }

        return user;
    }

    @Override
    public boolean isActiveForUpdate(Long userId) {
        return userRepository.findByIdForUpdate(userId)
                .map(user -> user.getStatus() == UserStatus.ACTIVE)
                .orElse(false);
    }
}
