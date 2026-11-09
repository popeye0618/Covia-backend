package com.covia.api.auth.controller;

import com.covia.api.auth.dto.LoginIn;
import com.covia.api.auth.dto.LoginSessionOut;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.service.LoginService;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class AuthController {

    private final LoginService loginService;

    @GetMapping("/csrf")
    public ResponseEntity<ApiResponse<CsrfToken>> csrf(CsrfToken token) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, token);
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<Void>> login(
            @Valid @RequestBody LoginIn loginIn,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        loginService.login(loginIn.email(), loginIn.password(), request, response);

        return ApiResponse.ok();
    }

    @GetMapping("/session")
    public ResponseEntity<ApiResponse<LoginSessionOut>> session(@AuthenticationPrincipal LoginUserDetails principal) {

        LoginSessionOut data = new LoginSessionOut(
                principal.getUserId(),
                principal.getUsername(),
                principal.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .toList()
        );

        return ApiResponse.ok(CommonSuccessCode.OK, null, data);
    }

}
