package com.covia.api.studysession.dto;

import com.covia.api.studysession.enums.RecordingMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public record SessionPlanUpdateIn(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = 120) String title,
        @NotBlank @Size(max = 1000) String goal,
        @Size(max = 4000) String description,
        LocalDateTime scheduledAt,
        @NotNull RecordingMode recording,
        @NotNull @Size(max = 100) List<@NotNull @Valid SessionPresentation> presentations
) {
}
