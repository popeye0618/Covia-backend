package com.covia.api.user.repository;

import com.covia.api.user.entity.AuthIdentity;
import com.covia.api.user.enums.Provider;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AuthIdentityRepository extends JpaRepository<AuthIdentity, Long> {

    boolean existsByProviderAndProviderSubject(Provider provider, String providerSubject);

    @EntityGraph(attributePaths = "user")
    Optional<AuthIdentity> findByProviderAndProviderSubject(
            Provider provider,
            String providerSubject
    );
}
