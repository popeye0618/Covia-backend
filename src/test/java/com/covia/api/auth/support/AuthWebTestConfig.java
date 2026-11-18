package com.covia.api.auth.support;

import com.covia.api.auth.controller.AuthController;
import com.covia.api.auth.controller.GuestAuthController;
import com.covia.api.auth.security.GuestAuthenticationProvider;
import com.covia.api.auth.service.GuestLoginService;
import com.covia.api.auth.service.GuestLoginSessionIssuer;
import com.covia.api.study.api.login.GuestLoginQuery;
import com.covia.api.study.api.login.GuestSessionAccess;
import com.covia.api.auth.security.AuthLogoutSuccessHandler;
import com.covia.api.auth.security.CustomUserDetailsService;
import com.covia.api.auth.security.SecurityConfig;
import com.covia.api.auth.service.LoginService;
import com.covia.api.auth.service.LoginSessionIssuer;
import com.covia.api.global.error.GlobalExceptionHandler;
import com.covia.api.user.api.UserAccountAccess;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

@TestConfiguration(proxyBeanMethods = false)
@EnableWebMvc
@EnableWebSecurity
@Import({AuthController.class, LoginService.class, LoginSessionIssuer.class, CustomUserDetailsService.class,
        SecurityConfig.class, AuthLogoutSuccessHandler.class, GlobalExceptionHandler.class,
        GuestAuthController.class, GuestLoginService.class, GuestLoginSessionIssuer.class, GuestAuthenticationProvider.class})
public class AuthWebTestConfig {

    @Bean
    GuestLoginQuery guestLoginQuery() {
        return mock(GuestLoginQuery.class);
    }

    @Bean
    GuestSessionAccess guestSessionAccess() {
        return mock(GuestSessionAccess.class);
    }

    // 웹 계층 테스트는 계정 잠금만 대체한다. 실제 트랜잭션은 탈퇴 통합 테스트에서 검증한다.
    @Bean
    UserAccountAccess users() {
        UserAccountAccess users = mock(UserAccountAccess.class);
        lenient().when(users.lockAndCheckActive(42L)).thenReturn(true);
        return users;
    }

    @Bean
    JsonMapper jsonMapper() {
        return new JsonMapper();
    }
}
