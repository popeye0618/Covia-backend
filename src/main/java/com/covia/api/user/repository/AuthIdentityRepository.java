package com.covia.api.user.repository;

import com.covia.api.user.entity.AuthIdentity;
import com.covia.api.user.enums.Provider;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuthIdentityRepository extends JpaRepository<AuthIdentity, Long> {

    boolean existsByProviderAndProviderSubject(Provider provider, String providerSubject);
}
