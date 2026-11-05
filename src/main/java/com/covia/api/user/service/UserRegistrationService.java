package com.covia.api.user.service;

import com.covia.api.global.error.BizException;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.entity.AuthIdentity;
import com.covia.api.user.entity.User;
import com.covia.api.user.enums.Provider;
import com.covia.api.user.error.UserErrorCode;
import com.covia.api.user.repository.AuthIdentityRepository;
import com.covia.api.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;

@Service
@RequiredArgsConstructor
public class UserRegistrationService implements UserRegistration {

    private final UserRepository userRepository;
    private final AuthIdentityRepository authIdentityRepository;

    @Override
    @Transactional
    public Long registerEmail(String email, String passwordHash, String displayName) {

        String normalizedEmail = email.strip().toLowerCase(Locale.ROOT);

        if (authIdentityRepository.existsByProviderAndProviderSubject(Provider.EMAIL, normalizedEmail)) {
            throw new BizException(UserErrorCode.EMAIL_ALREADY_REGISTERED);
        }

        User user = User.builder()
                .displayName(displayName)
                .build();

        AuthIdentity identity = AuthIdentity.createEmail(normalizedEmail, passwordHash);

        user.addAuthIdentity(identity);

        return userRepository.save(user).getId();
    }
}
