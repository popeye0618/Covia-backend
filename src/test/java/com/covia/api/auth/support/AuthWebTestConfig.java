package com.covia.api.auth.support;

import com.covia.api.auth.controller.AuthController;
import com.covia.api.auth.security.AuthLogoutSuccessHandler;
import com.covia.api.auth.security.CustomUserDetailsService;
import com.covia.api.auth.security.SecurityConfig;
import com.covia.api.auth.service.LoginService;
import com.covia.api.global.error.GlobalExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@EnableWebMvc
@EnableWebSecurity
@Import({AuthController.class, LoginService.class, CustomUserDetailsService.class,
        SecurityConfig.class, AuthLogoutSuccessHandler.class, GlobalExceptionHandler.class})
public class AuthWebTestConfig {

    @Bean
    JsonMapper jsonMapper() {
        return new JsonMapper();
    }
}
