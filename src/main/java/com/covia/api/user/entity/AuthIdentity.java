package com.covia.api.user.entity;

import com.covia.api.global.error.BizException;
import com.covia.api.user.enums.AuthIdentityStatus;
import com.covia.api.user.enums.Provider;
import com.covia.api.user.error.UserErrorCode;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

@Getter
@Entity
@Table(
        name = "auth_identities",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_auth_provider_subject",
                        columnNames = {"provider", "provider_subject"}
                ),
                @UniqueConstraint(
                        name = "uk_auth_user_provider",
                        columnNames = {"user_id", "provider"}
                )
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthIdentity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider", length = 30, nullable = false)
    private Provider provider;

    @Column(name = "provider_subject", length = 255, nullable = false)
    private String providerSubject;

    @Column(name = "password_hash", length = 255)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    private AuthIdentityStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    private AuthIdentity(Provider provider, String providerSubject, String passwordHash) {
        this.provider = provider;
        this.providerSubject = providerSubject;
        this.passwordHash = passwordHash;
        this.status = AuthIdentityStatus.ACTIVE;
    }

    public static AuthIdentity createEmail(String email, String passwordHash) {
        return new AuthIdentity(Provider.EMAIL, email, passwordHash);
    }

    void assignUser(User user) {
        if (this.user != null && this.user != user) {
            throw new BizException(UserErrorCode.AUTH_IDENTITY_ALREADY_LINKED);
        }
        this.user = user;
    }

    @PrePersist
    private void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    private void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    public void revokeForWithdrawal(LocalDateTime withdrawnAt) {
        Objects.requireNonNull(withdrawnAt, "withdrawnAt");

        this.status = AuthIdentityStatus.REVOKED;
        this.providerSubject = "withdrawn:" + UUID.randomUUID();
        this.passwordHash = null;

        if (this.revokedAt == null) {
            this.revokedAt = withdrawnAt;
        }
    }
}
