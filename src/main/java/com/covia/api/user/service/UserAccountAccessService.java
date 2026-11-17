package com.covia.api.user.service;

import com.covia.api.user.api.UserAccountAccess;
import com.covia.api.user.enums.UserStatus;
import com.covia.api.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class UserAccountAccessService implements UserAccountAccess {

    private final UserRepository userRepository;

    @Override
    public boolean lockAndCheckActive(Long userId) {
        return userRepository.findByIdForUpdate(userId)
                .map(user -> user.getStatus() == UserStatus.ACTIVE)
                .orElse(false);
    }
}
