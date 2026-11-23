package com.covia.api.study.dto;

import com.covia.api.study.enums.StudyRole;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.constraints.NotNull;

public final class StudyMemberRoleUpdateIn {
    @NotNull(message = "변경할 역할을 입력해주세요.")
    private StudyRole role;

    public StudyRole role() {
        return role;
    }

    @JsonSetter(value = "role", nulls = Nulls.FAIL)
    public void setRole(String value) {
        if (role != null) {
            throw new IllegalArgumentException("role은 한 번만 입력해주세요.");
        }
        role = switch (value) {
            case "OPERATOR" -> StudyRole.OPERATOR;
            case "MEMBER" -> StudyRole.MEMBER;
            default -> throw new IllegalArgumentException("역할은 OPERATOR 또는 MEMBER여야 합니다.");
        };
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 역할 변경 필드: " + field);
    }
}
