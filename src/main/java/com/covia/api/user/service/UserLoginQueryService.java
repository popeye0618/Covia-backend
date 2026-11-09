package com.covia.api.user.service;

import com.covia.api.user.api.login.UserLoginQuery;
import com.covia.api.user.api.login.dto.LoginAccount;
import com.covia.api.user.entity.AuthIdentity;
import com.covia.api.user.entity.User;
import com.covia.api.user.enums.AuthIdentityStatus;
import com.covia.api.user.enums.Provider;
import com.covia.api.user.enums.UserStatus;
import com.covia.api.user.repository.AuthIdentityRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserLoginQueryService implements UserLoginQuery {

    private final AuthIdentityRepository authIdentityRepository;

    @Override
    public Optional<LoginAccount> findByEmail(String email) {
        return authIdentityRepository
                .findByProviderAndProviderSubject(Provider.EMAIL, email)
                .map(this::toLoginAccount);
    }

    private LoginAccount toLoginAccount(AuthIdentity identity) {
        User user = identity.getUser();

        boolean loginAllowed =
                user.getStatus() == UserStatus.ACTIVE
                        && identity.getStatus() == AuthIdentityStatus.ACTIVE;

        return new LoginAccount(
                user.getId(),
                identity.getProviderSubject(),
                identity.getPasswordHash(),
                user.getRole().name(),
                loginAllowed
        );
    }
}
