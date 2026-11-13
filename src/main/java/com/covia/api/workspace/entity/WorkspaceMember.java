package com.covia.api.workspace.entity;

import com.covia.api.workspace.enums.WorkspaceMemberStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Objects;

@Getter
@Entity
@Table(
        name = "workspace_members",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_workspace_member",
                columnNames = {"workspace_id", "user_id"}
        )
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkspaceMember {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "workspace_id", nullable = false, updatable = false)
    private Workspace workspace;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "member_status", nullable = false, length = 20)
    private WorkspaceMemberStatus memberStatus;

    @Column(name = "joined_at", nullable = false)
    private LocalDateTime joinedAt;

    @Column(name = "left_at")
    private LocalDateTime leftAt;

    private WorkspaceMember(Workspace workspace, Long userId) {
        this.workspace = Objects.requireNonNull(workspace);
        this.userId = Objects.requireNonNull(userId);
        this.memberStatus = WorkspaceMemberStatus.ACTIVE;
    }

    public static WorkspaceMember join(Workspace workspace, Long userId) {
        workspace.requireOpen();
        return new WorkspaceMember(workspace, userId);
    }

    public void leave(LocalDateTime leftAt) {
        if (memberStatus == WorkspaceMemberStatus.ACTIVE) {
            this.leftAt = Objects.requireNonNull(leftAt, "leftAt");
            this.memberStatus = WorkspaceMemberStatus.LEFT;
        }
    }

    @PrePersist
    private void onCreate() {
        this.joinedAt = LocalDateTime.now();
    }
}
