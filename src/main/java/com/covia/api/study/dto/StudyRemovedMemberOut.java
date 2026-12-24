package com.covia.api.study.dto;

import java.time.LocalDateTime;

public record StudyRemovedMemberOut(
        Long userId,
        String displayName,
        LocalDateTime removedAt
) {
}
