package com.covia.api.user.api.login.dto;

public record LoginAccount(
        Long userId,
        String email,
        String passwordHash,
        String role,
        boolean loginAllowed
) {
}
