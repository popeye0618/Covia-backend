package com.covia.api.study.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.constraints.Size;

import java.util.Map;
import java.util.Set;

public record StudyUpdateIn(
        @Size(min = 1, max = 120) String title,
        @Size(min = 1, max = 255) String purpose,
        @Size(max = 2000) String description,
        boolean descriptionProvided
) {
    private static final Set<String> EDITABLE_FIELDS = Set.of("title", "purpose", "description");

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static StudyUpdateIn from(Map<String, Object> fields) {
        if (fields.isEmpty() || !EDITABLE_FIELDS.containsAll(fields.keySet())) {
            throw new IllegalArgumentException("이름, 학습 목적, 소개 중 수정할 항목을 입력해주세요.");
        }
        String description = fields.get("description") == null ? null : text(fields, "description");
        return new StudyUpdateIn(text(fields, "title"), text(fields, "purpose"),
                description == null || description.isEmpty() ? null : description, fields.containsKey("description"));
    }

    private static String text(Map<String, Object> fields, String key) {
        if (!fields.containsKey(key)) {
            return null;
        }
        if (fields.get(key) instanceof String value) {
            return value.strip();
        }
        throw new IllegalArgumentException(key + " 값은 문자열이어야 합니다.");
    }
}
