package com.covia.api.study.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public class StudyLeaderVersionIn {
    @NotNull @PositiveOrZero
    private Long expectedLeaderVersion;

    public Long expectedLeaderVersion() {
        return expectedLeaderVersion;
    }

    @JsonSetter("expectedLeaderVersion")
    public void setExpectedLeaderVersion(Object value) {
        expectedLeaderVersion = readInteger("expectedLeaderVersion", expectedLeaderVersion, value);
    }

    static long readInteger(String field, Long previous, Object value) {
        if (previous != null || !(value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(field + "에 정수를 한 번만 입력해주세요.");
        }
        return ((Number) value).longValue();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 필드: " + field);
    }
}
