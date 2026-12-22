package com.covia.api.studysession.dto;

import com.covia.api.studysession.enums.QuestionState;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record QuestionUpdateIn(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = 4000) String content,
        @NotNull QuestionState state,
        @Size(max = 4000) String summary
) {
}
