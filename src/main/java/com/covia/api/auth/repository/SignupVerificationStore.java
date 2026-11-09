package com.covia.api.auth.repository;

import com.covia.api.auth.enums.VerificationResult;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.global.error.BizException;
import com.covia.api.global.error.CommonErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class SignupVerificationStore {

    public static final Duration CODE_TTL = Duration.ofMinutes(5);
    private static final Duration COOLDOWN_TTL = Duration.ofMinutes(1);
    private static final Duration VERIFIED_TTL = Duration.ofMinutes(30);
    private static final int MAX_FAILURES = 5;

    private static final DefaultRedisScript<Long> SAVE_CODE_SCRIPT = loadScript("redis/signup/save-code.lua");
    private static final DefaultRedisScript<Long> VERIFY_CODE_SCRIPT = loadScript("redis/signup/verify-code.lua");

    private final StringRedisTemplate redisTemplate;

    public boolean saveCode(String sessionId, String email, String verificationCode) {
        Long result = redisTemplate.execute(
                SAVE_CODE_SCRIPT,
                verificationKeys(sessionId, email),
                verificationCode,
                String.valueOf(CODE_TTL.toSeconds())
        );

        if(result == null) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "인증코드 검증 결과를 받지 못했습니다.");
        }

        return result == 1L;
    }

    public VerificationResult verifyCode(String sessionId, String email, String inputCode) {
        Long result = redisTemplate.execute(
                VERIFY_CODE_SCRIPT,
                verificationKeys(sessionId, email),
                inputCode,
                String.valueOf(VERIFIED_TTL.toSeconds()),
                String.valueOf(MAX_FAILURES)
        );

        if (result == null) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "인증코드 검증 결과를 받지 못했습니다.");
        }

        return switch (result.intValue()) {
            case 1 -> VerificationResult.VERIFIED;
            case 0 -> VerificationResult.EXPIRED;
            case -1 -> VerificationResult.MISMATCH;
            case -2 -> VerificationResult.TOO_MANY_ATTEMPTS;
            default -> throw new BizException(CommonErrorCode.INTERNAL_ERROR, "인증코드 검증 결과를 받지 못했습니다.");
        };
    }

    public boolean tryStartCooldown(String email) {
        Boolean result = redisTemplate.opsForValue().setIfAbsent(
                "auth:signup:cooldown:" + email,
                "1",
                COOLDOWN_TTL
        );

        return Boolean.TRUE.equals(result);
    }

    public boolean isVerified(String sessionId, String email) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(verifiedKey(sessionId, email)));
    }

    public void deleteVerified(String sessionId, String email) {
        redisTemplate.delete(verifiedKey(sessionId, email));
    }

    private List<String> verificationKeys(String sessionId, String email) {
        String prefix = keyPrefix(sessionId, email);

        return List.of(
                prefix + ":code",
                prefix + ":failures",
                prefix + ":verified"
        );
    }

    private String verifiedKey(String sessionId, String email) {
        return keyPrefix(sessionId, email) + ":verified";
    }

    private String keyPrefix(String sessionId, String email) {
        return "auth:signup:{" + sessionId + "}:" + email;
    }

    private static DefaultRedisScript<Long> loadScript(String path) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(path));
        script.setResultType(Long.class);

        return script;
    }
}
