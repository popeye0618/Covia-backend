package com.covia.api.auth.controller;

import com.covia.api.auth.dto.LoginIn;
import com.covia.api.auth.dto.LoginSessionOut;
import com.covia.api.auth.error.AuthErrorCode;
import com.covia.api.auth.security.GuestPrincipal;
import com.covia.api.auth.service.LoginService;
import com.covia.api.global.error.BizException;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import com.covia.api.study.api.login.GuestSessionAccess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/auth")
public class AuthController {

    private final LoginService loginService;
    private final GuestSessionAccess guestSessionAccess;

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
    public ResponseEntity<ApiResponse<LoginSessionOut>> session(
            Authentication authentication,
            HttpServletRequest request
    ) {
        if (authentication.getPrincipal() instanceof GuestPrincipal guest
                && !guestSessionAccess.isActive(
                        guest.studyId(),
                        guest.guestId(),
                        guest.memberId()
                )) {
            SecurityContextHolder.clearContext();

            var session = request.getSession(false);

            if (session != null) {
                session.invalidate();
            }

            throw new BizException(AuthErrorCode.SESSION_INVALID);
        }

        LoginSessionOut data = LoginSessionOut.from(authentication);

        return ApiResponse.ok(
                CommonSuccessCode.OK,
                null,
                data
        );
    }
}
