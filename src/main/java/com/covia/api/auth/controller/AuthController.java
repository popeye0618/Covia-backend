package com.covia.api.auth.controller;

import com.covia.api.auth.dto.SignupIn;
import com.covia.api.auth.service.SignupService;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class AuthController {

    private final SignupService signupService;

    @GetMapping("/csrf")
    public ResponseEntity<ApiResponse<CsrfToken>> csrf(CsrfToken token) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, token);
    }

    @PostMapping("/signup")
    public ResponseEntity<ApiResponse<Void>> signup(@Valid @RequestBody SignupIn signupIn) {
        signupService.signup(signupIn);

        return ApiResponse.ok(CommonSuccessCode.CREATED);
    }
}
