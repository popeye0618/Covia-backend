package com.covia.api.studysession.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record SessionJoinOut(
        Status status,
        UUID reservationId,
        String serverUrl,
        String participantToken,
        Instant tokenExpiresAt
) {
    public enum Status { READY, SWITCH_REQUIRED }
}
