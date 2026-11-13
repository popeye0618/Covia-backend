package com.covia.api.workspace.entity;

import com.covia.api.global.error.BizException;
import com.covia.api.workspace.enums.WorkspaceType;
import com.covia.api.workspace.error.WorkspaceErrorCode;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Objects;

@Getter
@Entity
@Table(
        name = "workspaces",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_workspace_personal_owner",
                columnNames = "personal_owner_user_id"
        )
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Workspace {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_user_id", nullable = false)
    private Long ownerUserId;

    @Column(name = "personal_owner_user_id", updatable = false)
    private Long personalOwnerUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "workspace_type", nullable = false, length = 20, updatable = false)
    private WorkspaceType workspaceType;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @Column(name = "closed_at")
    private LocalDateTime closedAt;

    @Column(name = "retention_expires_at")
    private LocalDateTime retentionExpiresAt;

    private Workspace(
            Long ownerUserId,
            Long personalOwnerUserId,
            WorkspaceType workspaceType,
            String name
    ) {
        this.ownerUserId = Objects.requireNonNull(ownerUserId, "ownerUserId");
        this.personalOwnerUserId = personalOwnerUserId;
        this.workspaceType = Objects.requireNonNull(workspaceType, "workspaceType");
        this.name = validateName(name);
    }

    public static Workspace createPersonal(Long userId, String name) {
        return new Workspace(
                userId,
                userId,
                WorkspaceType.PERSONAL,
                name
        );
    }

    public static Workspace createOrganization(Long ownerUserId, String name) {
        return new Workspace(
                ownerUserId,
                null,
                WorkspaceType.ORGANIZATION,
                name
        );
    }

    private static String validateName(String name) {
        if (name == null) {
            throw new BizException(
                    WorkspaceErrorCode.INVALID_WORKSPACE_NAME
            );
        }

        String normalized = name.strip();

        if (normalized.isEmpty() || normalized.length() > 120) {
            throw new BizException(
                    WorkspaceErrorCode.INVALID_WORKSPACE_NAME
            );
        }

        return normalized;
    }

    public boolean isClosed() {
        return closedAt != null;
    }

    public void close(Long actingUserId, LocalDateTime closedAt) {
        requireOwner(actingUserId);
        requireOpen();

        this.closedAt = Objects.requireNonNull(closedAt, "closedAt");
        this.retentionExpiresAt = closedAt.plusYears(2);
    }

    public void transferOwnership(Long actingUserId, Long newOwnerUserId) {
        requireOwner(actingUserId);
        requireOpen();

        if (workspaceType != WorkspaceType.ORGANIZATION) {
            throw new BizException(WorkspaceErrorCode.PERSONAL_WORKSPACE_TRANSFER_NOT_ALLOWED);
        }

        if (newOwnerUserId == null || ownerUserId.equals(newOwnerUserId)) {
            throw new BizException(WorkspaceErrorCode.INVALID_TRANSFER_TARGET);
        }

        this.ownerUserId = newOwnerUserId;
    }

    public void requireOpen() {
        if (deletedAt != null || isClosed()) {
            throw new BizException(WorkspaceErrorCode.WORKSPACE_NOT_OPEN);
        }
    }

    private void requireOwner(Long actingUserId) {
        if (!ownerUserId.equals(actingUserId)) {
            throw new BizException(WorkspaceErrorCode.WORKSPACE_OWNER_REQUIRED);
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
}
