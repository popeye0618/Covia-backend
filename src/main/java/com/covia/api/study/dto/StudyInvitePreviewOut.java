package com.covia.api.study.dto;

import java.time.Instant;

public record StudyInvitePreviewOut(
        Long studyId,
        String studyTitle,
        boolean emailRestricted,
        Instant expiresAt
) {
}
