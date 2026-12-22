package com.covia.api.studysession.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public record SessionCreateIn(
        @NotBlank @Size(max = 120) String title,
        @NotBlank @Size(max = 1000) String goal,
        @Size(max = 4000) String description,
        LocalDateTime scheduledAt,
        @Size(max = 100) List<@NotNull @Valid CommonTaskCreateIn> commonTasks,
        @Size(max = 100) List<@NotNull @Valid PersonalTaskCreateIn> personalTasks
) {
    public SessionCreateIn {
        commonTasks = commonTasks == null ? List.of() : commonTasks;
        personalTasks = personalTasks == null ? List.of() : personalTasks;
    }
}
