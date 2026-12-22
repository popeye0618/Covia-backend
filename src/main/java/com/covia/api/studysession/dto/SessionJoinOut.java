package com.covia.api.studysession.dto;

import java.time.Instant;
import java.util.UUID;

public record SessionJoinOut(
        Status status,
        UUID reservationId,
        String serverUrl,
        String participantToken,
        Instant tokenExpiresAt
) {
    public enum Status { READY, SWITCH_REQUIRED }
}
