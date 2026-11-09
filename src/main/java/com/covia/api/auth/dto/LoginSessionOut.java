package com.covia.api.auth.dto;

import java.util.List;

public record LoginSessionOut(
        Long userId,
        String email,
        List<String> authorities
) {
}