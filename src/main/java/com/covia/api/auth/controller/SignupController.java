package com.covia.api.auth.controller;

import com.covia.api.auth.dto.SignupCodeRequestIn;
import com.covia.api.auth.dto.SignupCodeVerifyIn;
import com.covia.api.auth.dto.SignupIn;
import com.covia.api.auth.service.SignupService;
import com.covia.api.auth.service.SignupVerificationService;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth/signup")
public class SignupController {

    private final SignupService signupService;
    private final SignupVerificationService signupVerificationService;

    @PostMapping
    public ResponseEntity<ApiResponse<Void>> signup(
            @Valid @RequestBody SignupIn signupIn,
            HttpSession session
    ) {
        signupService.signup(session.getId(), signupIn);

        return ApiResponse.ok(CommonSuccessCode.CREATED);
    }

    @PostMapping("/email/code")
    public ResponseEntity<ApiResponse<Void>> sendEmailCode(
            @Valid @RequestBody SignupCodeRequestIn codeRequestIn,
            HttpSession session
    ) {
        signupVerificationService.requestCode(session.getId(), codeRequestIn.email());

        return ApiResponse.ok();
    }

    @PostMapping("/email/verify")
    public ResponseEntity<ApiResponse<Void>> verifyCode(
            @Valid @RequestBody SignupCodeVerifyIn codeVerifyIn,
            HttpSession session
    ) {
        signupVerificationService.verifyCode(session.getId(), codeVerifyIn.email(), codeVerifyIn.code());

        return ApiResponse.ok();
    }
}
