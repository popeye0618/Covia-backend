package com.covia.api.auth.dto;

import com.covia.api.auth.security.GuestPrincipal;
import com.covia.api.auth.security.LoginUserDetails;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.util.List;

public record LoginSessionOut(
        String accountType,
        Long userId,
        String email,
        Long guestId,
        Long studyId,
        Long memberId,
        List<String> authorities
) {
    public static LoginSessionOut from(Authentication authentication) {
        var roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(role ->
                        role != null && role.startsWith("ROLE_")
                )
                .toList();

        if (authentication.getPrincipal()
                instanceof LoginUserDetails user) {
            return new LoginSessionOut(
                    "USER",
                    user.getUserId(),
                    user.getUsername(),
                    null,
                    null,
                    null,
                    roles
            );
        }

        if (authentication.getPrincipal()
                instanceof GuestPrincipal guest) {
            return new LoginSessionOut(
                    "GUEST",
                    null,
                    null,
                    guest.guestId(),
                    guest.studyId(),
                    guest.memberId(),
                    roles
            );
        }

        throw new IllegalStateException("지원하지 않는 인증 주체입니다.");
    }
}