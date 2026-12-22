package com.covia.api.studysession.dto;

import java.time.Instant;
import java.util.UUID;

public sealed interface SessionSeatDecision {
    record Reserved(UUID reservationId, Instant expiresAt) implements SessionSeatDecision {}
    record Connected(UUID reservationId) implements SessionSeatDecision {}
    record SwitchRequired(UUID currentReservationId) implements SessionSeatDecision {}
}
