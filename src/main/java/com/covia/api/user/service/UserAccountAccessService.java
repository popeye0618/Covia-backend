package com.covia.api.user.service;

import com.covia.api.user.api.UserAccountAccess;
import com.covia.api.user.entity.User;
import com.covia.api.user.enums.UserStatus;
import com.covia.api.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class UserAccountAccessService implements UserAccountAccess {

    private final UserRepository userRepository;

    @Override
    public boolean lockAndCheckActive(Long userId) {
        return findActiveForUpdate(userId).isPresent();
    }

    @Override
    public Map<Long, String> lockActiveDisplayNames(Collection<Long> userIds) {
        Map<Long, String> displayNames = new HashMap<>();
        // 서로 다른 스터디에서 두 회원이 반대 순서로 요청해도 계정 잠금 순서는 같다.
        for (Long id : new TreeSet<>(userIds)) {
            findActiveForUpdate(id).ifPresent(user -> displayNames.put(id, user.getDisplayName()));
        }
        return displayNames;
    }

    private Optional<User> findActiveForUpdate(Long userId) {
        return userRepository.findByIdForUpdate(userId)
                .filter(user -> user.getStatus() == UserStatus.ACTIVE);
    }
}
