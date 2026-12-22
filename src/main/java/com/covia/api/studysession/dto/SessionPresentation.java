package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record SessionPresentation(
        @NotNull @Positive Long presenterId,
        @NotBlank @Size(max = 255) String topic
) {
}
