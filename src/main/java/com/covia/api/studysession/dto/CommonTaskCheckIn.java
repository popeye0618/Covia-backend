package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record CommonTaskCheckIn(
        @NotNull Boolean checked,
        @NotNull @PositiveOrZero Long taskVersion
) {
}
