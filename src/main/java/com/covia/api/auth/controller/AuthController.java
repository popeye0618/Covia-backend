package com.covia.api.auth.controller;

import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class AuthController {

    @GetMapping("/csrf")
    public ResponseEntity<ApiResponse<CsrfToken>> csrf(CsrfToken token) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, token);
    }


}
