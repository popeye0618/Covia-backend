package com.covia.api.auth.security;

import org.springframework.security.core.AuthenticatedPrincipal;

import java.io.Serial;
import java.io.Serializable;

public record GuestPrincipal(
        Long guestId,
        Long studyId,
        Long memberId
) implements AuthenticatedPrincipal, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Override
    public String getName() {
        return "guest:" + guestId;
    }
}
