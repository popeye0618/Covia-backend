package com.covia.api.auth.repository;

import com.covia.api.global.error.BizException;
import com.covia.api.global.error.CommonErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SignupVerificationStoreTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @InjectMocks
    private SignupVerificationStore store;

    @Test
    void missingSaveResultIsAnInternalError() {
        assertThatThrownBy(() -> store.saveCode("session", "member@example.com", "012345"))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_ERROR));
    }

    @Test
    void missingVerificationResultIsAnInternalError() {
        assertThatThrownBy(() -> store.verifyCode("session", "member@example.com", "012345"))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_ERROR));
    }

    @ParameterizedTest
    @ValueSource(longs = {2, -3})
    void unexpectedScriptResultIsNotTreatedAsSuccessfulVerification(long result) {
        when(redisTemplate.execute(org.mockito.ArgumentMatchers.<RedisScript<Long>>any(),
                anyList(), any(Object[].class))).thenReturn(result);

        assertThatThrownBy(() -> store.verifyCode("session", "member@example.com", "012345"))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(CommonErrorCode.INTERNAL_ERROR));
    }
}
