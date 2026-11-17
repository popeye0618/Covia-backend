package com.covia.api.study.dto;

import java.time.Instant;

/**
 * 아직 참여하지 않은 이메일 초대의 목록 응답. 링크 토큰과 해시는 노출하지 않는다.
 */
public record StudyInviteOut(
        Long id,
        Long studyId,
        String studyTitle,
        Long inviterUserId,
        String inviterDisplayName,
        String recipientEmail,
        Status status,
        Instant createdAt,
        Instant expiresAt
) {
    public StudyInviteOut(Long id, Long studyId, String studyTitle, Long inviterUserId,
                          String inviterDisplayName, String recipientEmail,
                          Instant createdAt, Instant expiresAt) {
        this(id, studyId, studyTitle, inviterUserId, inviterDisplayName, recipientEmail,
                expiresAt.isAfter(Instant.now()) ? Status.PENDING : Status.EXPIRED, createdAt, expiresAt);
    }

    public enum Status {
        PENDING,
        EXPIRED
    }
}
