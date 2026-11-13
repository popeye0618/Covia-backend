package com.covia.api.auth.controller;

import com.covia.api.auth.dto.WithdrawalIn;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.service.WithdrawalService;
import com.covia.api.global.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth/withdrawal")
public class WithdrawalController {

    private final WithdrawalService withdrawalService;

    @PostMapping
    public ResponseEntity<ApiResponse<Void>> withdrawal(
            @AuthenticationPrincipal LoginUserDetails principal,
            @Valid @RequestBody WithdrawalIn withdrawalIn,
            HttpServletRequest request
    ) {

        withdrawalService.withdraw(principal.getUserId(), withdrawalIn);

        // 요청 종료 시 Spring Session이 이미 삭제한 현재 세션을 다시 저장하지 않도록 한다.
        SecurityContextHolder.clearContext();
        var session = request.getSession(false);
        if (session != null) {
            try {
                session.invalidate();
            } catch (DataAccessException ex) {
                log.warn("탈퇴 요청의 현재 세션 무효화 실패: userId={}", principal.getUserId(), ex);
            }
        }
        return ApiResponse.ok();
    }
}
