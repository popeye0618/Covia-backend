package com.covia.api.study.entity;

import com.covia.api.global.error.BizException;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyErrorCode;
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
    public enum Status {ACTIVE, LEFT, REMOVED}

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "study_id", nullable = false, updatable = false)
    private Study study;

    @Column(updatable = false)
    private Long userId;

    @Column(updatable = false)
    private Long guestId;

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

    public static StudyMember forGuest(Study study, StudyGuest guest) {
        if (study.getId() == null || guest.getId() == null || !study.getId().equals(guest.getStudyId())) {
            throw new IllegalArgumentException("저장된 스터디와 해당 스터디의 게스트가 필요합니다.");
        }

        StudyMember member = new StudyMember();

        member.study = study;
        member.userId = null;
        member.guestId = guest.getId();
        member.memberStatus = Status.ACTIVE;
        member.memberRole = StudyRole.MEMBER;
        member.joinedAt = LocalDateTime.now();

        return member;
    }

    public void changeRole(StudyRole role) {
        study.requireActive();
        if (effectiveRole() == StudyRole.LEADER) {
            throw new BizException(StudyErrorCode.LEADER_ROLE_FIXED);
        }
        if (role != StudyRole.OPERATOR && role != StudyRole.MEMBER) {
            throw new IllegalArgumentException("멤버십에는 운영자 또는 스터디원 역할이 필요합니다.");
        }
        memberRole = role;
    }

    public void leave() {
        if (study.getStatus() == Study.Status.ACTIVE && effectiveRole() == StudyRole.LEADER) {
            throw new BizException(StudyErrorCode.LEADER_CANNOT_LEAVE);
        }
        memberStatus = Status.LEFT;
        leftAt = LocalDateTime.now();
    }

    public StudyRole effectiveRole() {
        if (userId != null && userId.equals(study.getLeaderUserId())) {
            return StudyRole.LEADER;
        }

        return memberRole;
    }
}
