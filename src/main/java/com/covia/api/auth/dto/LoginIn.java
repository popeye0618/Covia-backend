package com.covia.api.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.Locale;

public record LoginIn(
        @NotBlank @Email @Size(max = 255)
        String email,

        @NotBlank @Size(max = 72)
        String password
) {
    public LoginIn {
        if (email != null) {
            email = email.strip().toLowerCase(Locale.ROOT);
        }
    }
}