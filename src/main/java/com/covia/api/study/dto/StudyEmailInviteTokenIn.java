package com.covia.api.study.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record StudyEmailInviteTokenIn(
        @NotBlank(message = "이메일 초대 토큰을 입력해주세요.")
        // 8자 형식은 V11 이전 이메일 링크를 위한 호환 입력이다.
        @Pattern(regexp = "(?:[A-Za-z0-9_-]{43}|[A-HJ-NP-Z2-9]{8})",
                message = "올바른 이메일 초대 토큰을 입력해주세요.")
        String token
) {
    public StudyEmailInviteTokenIn {
        token = token == null ? null : token.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 이메일 초대 필드: " + field);
    }
}
