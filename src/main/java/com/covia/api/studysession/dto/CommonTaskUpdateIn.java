package com.covia.api.studysession.dto;

import com.covia.api.studysession.enums.CheckPolicy;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record CommonTaskUpdateIn(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = 1000) String content,
        @Size(max = 40) String activity,
        CheckPolicy checks
) {
}
