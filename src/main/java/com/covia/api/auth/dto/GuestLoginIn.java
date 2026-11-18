package com.covia.api.auth.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Locale;

public record GuestLoginIn(
        @NotBlank
        @Pattern(regexp = "[0-9a-f]{32}")
        String studyPublicId,

        @NotBlank
        @Email
        @Size(max = 255)
        String email,

        @NotBlank
        @Size(max = 72)
        String password
) {
    public GuestLoginIn {
        if (studyPublicId != null) {
            studyPublicId = studyPublicId.strip()
                    .toLowerCase(Locale.ROOT);
        }

        if (email != null) {
            email = email.strip()
                    .toLowerCase(Locale.ROOT);
        }
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 게스트 로그인 필드: " + field);
    }
}