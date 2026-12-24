package com.covia.api.studysession;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.error.BizException;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 화상 API 테스트가 함께 쓰는 로그인과 결과 확인. */
final class LiveApi {
    private LiveApi() {
    }

    static RequestPostProcessor login(long userId) {
        return user(new LoginUserDetails(new LoginAccount(userId, "member@example.test", null, "USER", true)));
    }

    static void accepts(ResultActions result) throws Exception {
        result.andExpect(status().isOk()).andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    static ResultActions rejects(ResultActions result, ErrorCode code) throws Exception {
        return result.andExpect(status().is(code.getHttpStatus().value()))
                .andExpect(jsonPath("$.code").value(code.getCode()));
    }

    /** 서비스를 직접 부른 요청이 이 오류로 거절된다. */
    static void fails(Runnable operation, ErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
}
