package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CommonTaskCreateIn(
        @NotBlank @Size(max = 1000) String content,
        @Size(max = 40) String activity
) {
}
