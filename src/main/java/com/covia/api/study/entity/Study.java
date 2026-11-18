package com.covia.api.study.entity;

import com.covia.api.study.enums.PermissionScope;
import com.covia.api.study.enums.StudyAction;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "studies")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Study {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false, length = 32, unique = true)
    private String publicId;

    @Column(nullable = false, updatable = false)
    private Long createdByUserId;
    private Long leaderUserId;

    @Column(nullable = false, length = 120)
    private String title;
    @Column(nullable = false, length = 255)
    private String purpose;
    @Column(columnDefinition = "text")
    private String description;

    private LocalDateTime createdAt;
    private LocalDateTime deletedAt;

    @ElementCollection
    @CollectionTable(name = "study_action_permissions", joinColumns = @JoinColumn(name = "study_id"))
    @MapKeyColumn(name = "action_name", length = 32)
    @MapKeyEnumerated(EnumType.STRING)
    @Enumerated(EnumType.STRING)
    @Column(name = "allowed_scope", nullable = false, length = 24)
    private Map<StudyAction, PermissionScope> permissions;

    public Study(Long creatorId, String title, String purpose, String description,
                 Map<StudyAction, PermissionScope> overrides) {
        this.publicId = UUID.randomUUID().toString().replace("-", "");
        this.createdByUserId = creatorId;
        this.leaderUserId = creatorId;
        this.title = title;
        this.purpose = purpose;
        this.description = description;
        this.permissions = StudyAction.initialPermissions(overrides);
        this.createdAt = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
    }

    public void updateDetails(String title, String purpose, String description, boolean descriptionProvided) {
        if (title != null) {
            this.title = title;
        }
        if (purpose != null) {
            this.purpose = purpose;
        }
        if (descriptionProvided) {
            this.description = description;
        }
    }

    public void updatePermissions(Map<StudyAction, PermissionScope> changes) {
        StudyAction.validatePermissions(changes);
        permissions.putAll(changes);
    }
}
