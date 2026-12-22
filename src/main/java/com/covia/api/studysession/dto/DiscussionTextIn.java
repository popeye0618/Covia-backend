package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DiscussionTextIn(
        @NotBlank @Size(max = 4000) String content
) {
}
