package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record MaterialLinkUpdateIn(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = 255) String title,
        @NotBlank @Size(max = 2048) String url
) {
}
