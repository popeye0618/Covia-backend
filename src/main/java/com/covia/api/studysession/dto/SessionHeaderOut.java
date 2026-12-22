package com.covia.api.studysession.dto;

import com.covia.api.studysession.enums.RecordingMode;
import com.covia.api.studysession.enums.SessionStatus;

import java.time.LocalDateTime;

public record SessionHeaderOut(
        long id,
        int sessionNo,
        String title,
        String goal,
        String description,
        LocalDateTime scheduledAt,
        SessionStatus status,
        RecordingMode recording,
        long version,
        LocalDateTime startedAt,
        LocalDateTime endedAt
) {
}
