package com.covia.api.study.dto;

import java.time.Instant;

public record StudyInviteCodeOut(
        String code,
        Long studyId,
        Instant expiresAt
) {
}
