package com.covia.api.studysession.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record SessionJoinIn(
        @NotNull
        UUID deviceId,
        Boolean recordingConsent,
        UUID confirmedReservationId
) {
}
