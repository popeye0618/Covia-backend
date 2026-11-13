package com.covia.api.user.entity;

import com.covia.api.user.enums.UserRole;
import com.covia.api.user.enums.UserStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Getter
@Entity
@Table(name = "users")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "display_name", length = 100, nullable = false)
    private String displayName;

    @Enumerated(value = EnumType.STRING)
    private UserStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private UserRole role;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "withdrawn_at")
    private LocalDateTime withdrawnAt;

    @OneToMany(mappedBy = "user", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<AuthIdentity> authIdentityList = new ArrayList<>();

    @Builder
    private User(String displayName) {
        this.displayName = displayName;
        this.status = UserStatus.ACTIVE;
        this.role = UserRole.USER;
    }

    public void addAuthIdentity(AuthIdentity identity) {
        identity.assignUser(this);

        if (!authIdentityList.contains(identity)) {
            authIdentityList.add(identity);
        }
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

    public void withdraw(LocalDateTime withdrawnAt) {
        Objects.requireNonNull(withdrawnAt, "withdrawnAt");

        if (this.status == UserStatus.WITHDRAWN) {
            return;
        }

        for (AuthIdentity identity : authIdentityList) {
            identity.revokeForWithdrawal(withdrawnAt);
        }

        this.status = UserStatus.WITHDRAWN;
        this.withdrawnAt = withdrawnAt;
    }
}
