package com.covia.api.user.repository;

import com.covia.api.user.entity.AuthIdentity;
import com.covia.api.user.enums.Provider;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface AuthIdentityRepository extends JpaRepository<AuthIdentity, Long> {

    boolean existsByProviderAndProviderSubject(Provider provider, String providerSubject);

    @EntityGraph(attributePaths = "user")
    Optional<AuthIdentity> findByProviderAndProviderSubject(
            Provider provider,
            String providerSubject
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select ai
            from AuthIdentity ai
            where ai.user.id = :userId
            order by ai.id
            """)
    List<AuthIdentity> findAllByUserIdForUpdate(
            @Param("userId") Long userId
    );
}
