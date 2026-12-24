package com.covia.api.study.repository;

import com.covia.api.global.error.BizException;
import com.covia.api.global.util.InviteCodeGenerator;
import com.covia.api.study.error.StudyInviteErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;

@Repository
public class StudyInviteStore {

    private static final Duration CODE_TTL = Duration.ofHours(1);
    private static final int MAX_GENERATION_ATTEMPTS = 5;

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final String namespace;

    public StudyInviteStore(
            StringRedisTemplate redis,
            JsonMapper json,
            @Value("${app.study-invite.namespace}") String namespace
    ) {
        this.redis = redis;
        this.json = json;
        this.namespace = namespace;
    }

    public IssuedInvite issue(Long studyId, Long issuedByUserId, long leaderVersion) {
        for (int attempt = 0; attempt < MAX_GENERATION_ATTEMPTS; attempt++) {
            String code = InviteCodeGenerator.generate();

            InviteData data = new InviteData(
                    studyId,
                    issuedByUserId,
                    null,
                    Instant.now().plus(CODE_TTL),
                    leaderVersion
            );

            Boolean saved = redis.opsForValue().setIfAbsent(
                    key(code),
                    json.writeValueAsString(data),
                    CODE_TTL
            );

            if (Boolean.TRUE.equals(saved)) {
                return new IssuedInvite(code, data);
            }

            if (saved == null) {
                throw new BizException(StudyInviteErrorCode.ISSUE_FAILED);
            }
        }
        throw new BizException(StudyInviteErrorCode.ISSUE_FAILED);
    }

    public InviteData requireValid(String code) {
        String value = redis.opsForValue().get(key(code));

        if (value == null) {
            throw new BizException(StudyInviteErrorCode.INVALID_INVITE);
        }

        InviteData data = json.readValue(value, InviteData.class);

        // 이전 이메일 초대의 Redis 데이터는 공유 코드 참여 권한으로 사용할 수 없다.
        if (data.recipientEmail() != null || !data.expiresAt().isAfter(Instant.now())) {
            throw new BizException(StudyInviteErrorCode.INVALID_INVITE);
        }

        return data;
    }

    private String key(String code) {
        return namespace + ":code:" + code;
    }

    public record InviteData(
            Long studyId,
            Long issuedByUserId,
            String recipientEmail,
            Instant expiresAt,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) Long leaderVersion
    ) {
        public InviteData {
            // 기존 Redis 코드에는 버전이 없다. 최초 승계 전의 임기로 읽는다.
            if (leaderVersion == null) {
                leaderVersion = 0L;
            }
        }

        public Instant issuedAt() {
            return expiresAt.minus(CODE_TTL);
        }
    }

    public record IssuedInvite(
            String code,
            InviteData data
    ) {
    }
}
