package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record AnswerUpdateIn(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = 4000) String content
) {
}
