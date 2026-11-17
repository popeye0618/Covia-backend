package com.covia.api.study.dto;

import com.covia.api.study.enums.PermissionScope;
import com.covia.api.study.enums.StudyAction;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.Map;

public record StudyCreateIn(
        @NotBlank @Size(max = 120) String title,
        @NotBlank @Size(max = 255) String purpose,
        @Size(max = 2000) String description,
        Map<StudyAction, PermissionScope> permissions
) {
    public StudyCreateIn {
        title = title == null ? null : title.strip();
        purpose = purpose == null ? null : purpose.strip();
        description = description == null || description.isBlank() ? null : description.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 스터디 생성 필드: " + field);
    }
}
