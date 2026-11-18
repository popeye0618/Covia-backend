package com.covia.api.auth.controller;

import com.covia.api.auth.dto.GuestLoginIn;
import com.covia.api.auth.service.GuestLoginService;
import com.covia.api.global.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth/guest")
public class GuestAuthController {

    private final GuestLoginService guestLoginService;

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<Void>> login(
            @Valid @RequestBody GuestLoginIn input,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        guestLoginService.login(input, request, response);
        return ApiResponse.ok();
    }
}
