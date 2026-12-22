package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record MaterialLinkCreateIn(
        @Positive Long taskId,
        @NotBlank @Size(max = 255) String title,
        @NotBlank @Size(max = 2048) String url
) {
}
