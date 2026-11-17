package com.covia.api.study.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.util.Locale;

public record StudyInviteCodeIn(
        @NotBlank(message = "초대코드를 입력해주세요.")
        @Pattern(
                regexp = "[A-HJ-NP-Z2-9]{8}",
                message = "올바른 8자리 초대코드를 입력해주세요."
        )
        String code
) {
    public StudyInviteCodeIn {
        if (code != null) {
            code = code.strip().toUpperCase(Locale.ROOT);
        }
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 초대 참여 필드: " + field);
    }
}
