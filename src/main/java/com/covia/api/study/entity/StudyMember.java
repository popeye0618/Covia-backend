package com.covia.api.study.entity;

import com.covia.api.study.enums.StudyRole;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Table(name = "study_members")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StudyMember {
    public enum Status { ACTIVE, LEFT, REMOVED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "study_id", nullable = false, updatable = false)
    private Study study;

    @Column(nullable = false, updatable = false)
    private Long userId;
    @Enumerated(EnumType.STRING)
    private Status memberStatus;
    @Enumerated(EnumType.STRING)
    private StudyRole memberRole;
    private LocalDateTime joinedAt;
    private LocalDateTime leftAt;

    public StudyMember(Study study, Long userId) {
        this.study = study;
        this.userId = userId;
        this.memberStatus = Status.ACTIVE;
        this.memberRole = StudyRole.MEMBER;
        this.joinedAt = LocalDateTime.now();
    }

    public StudyRole effectiveRole() {
        return userId.equals(study.getLeaderUserId()) ? StudyRole.LEADER : memberRole;
    }
}
