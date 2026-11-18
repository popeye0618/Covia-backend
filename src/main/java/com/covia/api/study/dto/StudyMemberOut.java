package com.covia.api.study.dto;

import com.covia.api.study.enums.StudyRole;

import java.time.LocalDateTime;

public record StudyMemberOut(
        Long memberId,
        Long userId,
        String displayName,
        StudyRole role,
        LocalDateTime joinedAt
) {
    public StudyMemberOut(Long memberId, Long userId, String displayName, StudyRole memberRole,
                          LocalDateTime joinedAt, Long leaderUserId) {
        this(memberId, userId, displayName,
                userId != null && userId.equals(leaderUserId) ? StudyRole.LEADER : memberRole, joinedAt);
    }
}
