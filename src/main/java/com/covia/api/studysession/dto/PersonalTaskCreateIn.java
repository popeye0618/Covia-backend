package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record PersonalTaskCreateIn(
        @Positive Long ownerId,
        @NotBlank @Size(max = 1000) String content
) {
}
