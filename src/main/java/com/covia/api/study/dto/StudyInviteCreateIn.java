package com.covia.api.study.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.Locale;

/**
 * 이메일로 보내는 스터디 초대 요청. 수신자는 해당 이메일로 가입·로그인한 뒤 참여한다.
 * 스터디 ID는 경로에서, 발신자 ID는 인증 정보에서 가져온다.
 */
public record StudyInviteCreateIn(
        @NotBlank(message = "초대받을 이메일을 입력해주세요.")
        @Email(message = "올바른 이메일 형식이 아닙니다.")
        @Size(max = 255, message = "이메일은 255자 이하여야 합니다.")
        String email
) {
    public StudyInviteCreateIn {
        if (email != null) {
            email = email.strip().toLowerCase(Locale.ROOT);
        }
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 스터디 초대 필드: " + field);
    }
}
