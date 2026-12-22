package com.covia.api.auth.repository;

import com.covia.api.auth.enums.VerificationResult;
import com.covia.api.auth.support.IsolatedRedisServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Tag("redis-integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SignupVerificationStoreIntegrationTest {

    @TempDir
    private static Path redisDirectory;

    private IsolatedRedisServer redisServer;
    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redisTemplate;
    private SignupVerificationStore store;
    private String session;
    private String email;

    @BeforeAll
    void startIsolatedRedis() throws Exception {
        redisServer = IsolatedRedisServer.start(redisDirectory);
        connectionFactory = new LettuceConnectionFactory("127.0.0.1", redisServer.port());
        connectionFactory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        store = new SignupVerificationStore(redisTemplate);
        try (var connection = connectionFactory.getConnection()) {
            assertThat(connection.ping()).isEqualTo("PONG");
        }
    }

    @AfterAll
    void stopIsolatedRedis() throws Exception {
        try {
            if (connectionFactory != null) {
                connectionFactory.destroy();
            }
        } finally {
            if (redisServer != null) {
                redisServer.close();
            }
        }
    }

    @BeforeEach
    void useIndependentVerificationKeys() {
        session = UUID.randomUUID().toString();
        email = "signup-" + UUID.randomUUID() + "@example.com";
    }

    @Test
    void savesSixDigitCodeIncludingLeadingZeroForFiveMinutes() {
        assertThat(store.saveCode(session, email, "012345")).isTrue();

        assertThat(redisTemplate.opsForValue().get(key("code"))).isEqualTo("012345");
        assertTtl(key("code"), 300);
        assertThat(store.isVerified(session, email)).isFalse();
    }

    @Test
    void resendReplacesOldCodeResetsFailuresAndRestoresCodeLifetime() {
        store.saveCode(session, email, "012345");
        store.verifyCode(session, email, "999999");
        store.verifyCode(session, email, "999999");
        redisTemplate.expire(key("code"), Duration.ofSeconds(30));

        assertThat(store.saveCode(session, email, "654321")).isTrue();

        assertThat(redisTemplate.hasKey(key("failures"))).isFalse();
        assertTtl(key("code"), 300);
        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.MISMATCH);
        assertThat(store.verifyCode(session, email, "654321")).isEqualTo(VerificationResult.VERIFIED);
    }

    @Test
    void verifiedEmailRejectsResendWithoutExtendingVerificationLifetime() {
        store.saveCode(session, email, "012345");
        store.verifyCode(session, email, "012345");
        redisTemplate.expire(key("verified"), Duration.ofSeconds(30));

        assertThat(store.saveCode(session, email, "654321")).isFalse();

        assertThat(store.isVerified(session, email)).isTrue();
        assertThat(redisTemplate.hasKey(key("code"))).isFalse();
        assertThat(redisTemplate.hasKey(key("failures"))).isFalse();
        assertTtl(key("verified"), 30);
    }

    @Test
    void absentCodeCannotVerifyEmailOrCreateFailureCounter() {
        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.EXPIRED);

        assertThat(store.isVerified(session, email)).isFalse();
        assertThat(redisTemplate.hasKey(key("failures"))).isFalse();
    }

    @Test
    void expiredCodeCannotVerifyEmail() {
        store.saveCode(session, email, "012345");
        expireAndWait(key("code"));

        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.EXPIRED);
        assertThat(store.isVerified(session, email)).isFalse();
    }

    @Test
    void correctCodeIsConsumedAndClearsFailuresWhileVerificationLastsThirtyMinutes() {
        store.saveCode(session, email, "012345");
        store.verifyCode(session, email, "999999");

        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.VERIFIED);

        assertThat(store.isVerified(session, email)).isTrue();
        assertThat(redisTemplate.hasKey(key("code"))).isFalse();
        assertThat(redisTemplate.hasKey(key("failures"))).isFalse();
        assertTtl(key("verified"), 1800);
        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.EXPIRED);
    }

    @Test
    void fifthWrongCodeLocksFurtherAttemptsWithoutExtendingTheOriginalLifetime() {
        store.saveCode(session, email, "012345");
        redisTemplate.expire(key("code"), Duration.ofSeconds(90));

        for (int attempt = 1; attempt <= 4; attempt++) {
            assertThat(store.verifyCode(session, email, "999999"))
                    .as("wrong attempt %s", attempt).isEqualTo(VerificationResult.MISMATCH);
            assertThat(redisTemplate.opsForValue().get(key("failures"))).isEqualTo(String.valueOf(attempt));
            long codeTtl = redisTemplate.getExpire(key("code"), TimeUnit.MILLISECONDS);
            long failuresTtl = redisTemplate.getExpire(key("failures"), TimeUnit.MILLISECONDS);
            // 스크립트가 남은 시간을 읽고 다시 설정하는 사이 몇 밀리초가 지날 수 있다.
            assertThat(failuresTtl).isPositive().isLessThanOrEqualTo(codeTtl + 100);
            assertThat(store.isVerified(session, email)).isFalse();
        }

        assertThat(store.verifyCode(session, email, "999999")).isEqualTo(VerificationResult.TOO_MANY_ATTEMPTS);
        assertThat(redisTemplate.hasKey(key("code"))).isFalse();
        assertThat(redisTemplate.opsForValue().get(key("failures"))).isEqualTo("5");
        assertTtl(key("failures"), 90);
        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.TOO_MANY_ATTEMPTS);
        assertThat(store.isVerified(session, email)).isFalse();
    }

    @Test
    void resendAfterLockoutAllowsVerificationWithTheNewCode() {
        store.saveCode(session, email, "012345");
        for (int attempt = 0; attempt < 5; attempt++) {
            store.verifyCode(session, email, "999999");
        }

        assertThat(store.saveCode(session, email, "654321")).isTrue();

        assertThat(redisTemplate.hasKey(key("failures"))).isFalse();
        assertThat(store.verifyCode(session, email, "654321")).isEqualTo(VerificationResult.VERIFIED);
    }

    @Test
    void lockoutExpiresWithTheOriginalCodeLifetime() {
        store.saveCode(session, email, "012345");
        for (int attempt = 0; attempt < 5; attempt++) {
            store.verifyCode(session, email, "999999");
        }
        expireAndWait(key("failures"));

        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.EXPIRED);
    }

    @Test
    void codeAndVerificationAreIsolatedByBothSessionAndEmail() {
        store.saveCode(session, email, "012345");

        assertThat(store.verifyCode("other-session", email, "012345")).isEqualTo(VerificationResult.EXPIRED);
        assertThat(store.verifyCode(session, "other@example.com", "012345")).isEqualTo(VerificationResult.EXPIRED);
        assertThat(store.verifyCode(session, email, "012345")).isEqualTo(VerificationResult.VERIFIED);

        assertThat(store.isVerified("other-session", email)).isFalse();
        assertThat(store.isVerified(session, "other@example.com")).isFalse();
        assertThat(store.isVerified(session, email)).isTrue();
    }

    @Test
    void verificationCannotBeUsedAfterItsExpiry() {
        store.saveCode(session, email, "012345");
        store.verifyCode(session, email, "012345");
        expireAndWait(key("verified"));

        assertThat(store.isVerified(session, email)).isFalse();
        assertThat(store.saveCode(session, email, "654321")).isTrue();
    }

    @Test
    void clearingVerificationPreservesOtherSessionsAndEmails() {
        store.saveCode(session, email, "012345");
        store.verifyCode(session, email, "012345");
        store.saveCode("other-session", email, "012345");
        store.verifyCode("other-session", email, "012345");
        store.saveCode(session, "other@example.com", "012345");
        store.verifyCode(session, "other@example.com", "012345");

        store.deleteVerified(session, email);

        assertThat(store.isVerified(session, email)).isFalse();
        assertThat(store.isVerified("other-session", email)).isTrue();
        assertThat(store.isVerified(session, "other@example.com")).isTrue();
    }

    @Test
    void resendCooldownLastsOneMinuteAndIsScopedToEmail() {
        assertThat(store.tryStartCooldown(email)).isTrue();
        assertThat(store.tryStartCooldown(email)).isFalse();
        assertThat(store.tryStartCooldown("other-" + email)).isTrue();
        assertTtl(cooldownKey(), 60);
    }

    @Test
    void requestDuringCooldownDoesNotRestartItsLifetime() {
        store.tryStartCooldown(email);
        redisTemplate.expire(cooldownKey(), Duration.ofSeconds(30));

        assertThat(store.tryStartCooldown(email)).isFalse();

        assertTtl(cooldownKey(), 30);
    }

    @Test
    void expiredCooldownAllowsAnotherRequest() {
        store.tryStartCooldown(email);
        expireAndWait(cooldownKey());

        assertThat(store.tryStartCooldown(email)).isTrue();
        assertTtl(cooldownKey(), 60);
    }

    @Test
    void concurrentRequestsAcquireOnlyOneCooldown() throws Exception {
        List<Boolean> results = concurrently(10, () -> store.tryStartCooldown(email));

        assertThat(results).filteredOn(Boolean.TRUE::equals).hasSize(1);
        assertTtl(cooldownKey(), 60);
    }

    @Test
    void concurrentCorrectSubmissionsConsumeTheCodeExactlyOnce() throws Exception {
        store.saveCode(session, email, "012345");

        List<VerificationResult> results = concurrently(10, () -> store.verifyCode(session, email, "012345"));

        assertThat(results).filteredOn(result -> result == VerificationResult.VERIFIED).hasSize(1);
        assertThat(results).filteredOn(result -> result == VerificationResult.EXPIRED).hasSize(9);
        assertThat(store.isVerified(session, email)).isTrue();
        assertThat(redisTemplate.hasKey(key("code"))).isFalse();
    }

    @Test
    void concurrentWrongSubmissionsDoNotBypassTheFiveAttemptLimit() throws Exception {
        store.saveCode(session, email, "012345");

        List<VerificationResult> results = concurrently(10, () -> store.verifyCode(session, email, "999999"));

        assertThat(results).filteredOn(result -> result == VerificationResult.MISMATCH).hasSize(4);
        assertThat(results).filteredOn(result -> result == VerificationResult.TOO_MANY_ATTEMPTS).hasSize(6);
        assertThat(redisTemplate.opsForValue().get(key("failures"))).isEqualTo("5");
        assertThat(redisTemplate.hasKey(key("code"))).isFalse();
        assertThat(store.isVerified(session, email)).isFalse();
    }

    private String key(String suffix) {
        return "auth:signup:{" + session + "}:" + email + ":" + suffix;
    }

    private String cooldownKey() {
        return "auth:signup:cooldown:" + email;
    }

    private void assertTtl(String key, long expectedSeconds) {
        assertThat(redisTemplate.getExpire(key, TimeUnit.MILLISECONDS))
                .as("TTL for %s", key)
                .isBetween(expectedSeconds * 1000 - 10_000, expectedSeconds * 1000);
    }

    private void expireAndWait(String key) {
        assertThat(redisTemplate.expire(key, Duration.ofMillis(20))).isTrue();
        await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10))
                .until(() -> !Boolean.TRUE.equals(redisTemplate.hasKey(key)));
    }

    private static <T> List<T> concurrently(int count, Callable<T> action) throws Exception {
        var ready = new CountDownLatch(count);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                    return action.call();
                }));
            }
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                start.countDown();
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(5, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
