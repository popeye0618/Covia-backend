package com.covia.api.study.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "study_invites")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StudyInvite {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private Long studyId;
    @Column(nullable = false, updatable = false)
    private Long issuedByUserId;
    @Column(nullable = false, updatable = false)
    private long leaderVersion;
    @Column(updatable = false, length = 64)
    private String codeValue;
    @Column(updatable = false, length = 64)
    private String tokenHash;
    @Column(updatable = false, length = 255)
    private String recipientEmail;
    @Column(nullable = false, updatable = false)
    private Instant createdAt;
    @Column(nullable = false, updatable = false)
    private Instant expiresAt;
    private Instant usedAt;
    private Long usedByUserId;
    private Instant revokedAt;

    public StudyInvite(Long studyId, Long issuedByUserId, long leaderVersion, String recipientEmail,
                       String tokenHash, Instant createdAt, Instant expiresAt) {
        this.studyId = studyId;
        this.issuedByUserId = issuedByUserId;
        this.leaderVersion = leaderVersion;
        this.tokenHash = tokenHash;
        this.recipientEmail = recipientEmail;
        this.createdAt = createdAt.truncatedTo(ChronoUnit.MICROS);
        this.expiresAt = expiresAt.truncatedTo(ChronoUnit.MICROS);
    }
}
