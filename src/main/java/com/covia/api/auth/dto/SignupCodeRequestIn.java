package com.covia.api.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.Locale;

public record SignupCodeRequestIn(
        @NotBlank(message = "이메일을 입력해주세요.")
        @Email(message = "올바른 이메일 형식이 아닙니다.")
        @Size(max = 255, message = "이메일은 255자 이하여야 합니다.")
        String email
) {
    public SignupCodeRequestIn {
        if (email != null) {
            email = email.strip().toLowerCase(Locale.ROOT);
        }
    }
}