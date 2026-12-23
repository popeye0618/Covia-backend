package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record SessionLeaveIn(
        @NotNull UUID reservationId
) {
}
