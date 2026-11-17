package com.covia.api.study.dto;

import com.covia.api.study.enums.PermissionScope;
import com.covia.api.study.enums.StudyAction;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotEmpty;

import java.util.Map;

public record StudyPermissionsUpdateIn(
        @NotEmpty(message = "변경할 권한을 한 개 이상 입력해주세요.")
        Map<StudyAction, PermissionScope> permissions
) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 권한 설정 필드: " + field);
    }
}
