package com.covia.api.studysession.service;

import com.covia.api.global.error.BizException;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.StudySessionRepository;
import io.livekit.server.WebhookReceiver;
import livekit.LivekitWebhook.WebhookEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class LiveEventService {
    private final SessionLiveEntryService seats;
    private final StudySessionRepository sessions;
    private final LiveRoomClient rooms;
    private final WebhookReceiver receiver;

    public LiveEventService(SessionLiveEntryService seats, StudySessionRepository sessions, LiveRoomClient rooms,
                            @Value("${app.livekit.url}") String serverUrl,
                            @Value("${app.livekit.api-key}") String apiKey,
                            @Value("${app.livekit.api-secret}") String apiSecret) {
        this.seats = seats;
        this.sessions = sessions;
        this.rooms = rooms;
        this.receiver = serverUrl.isBlank() || apiKey.isBlank() || apiSecret.isBlank()
                ? null : new WebhookReceiver(apiKey, apiSecret);
    }

    public void handle(String authorization, String body) {
        var event = verify(authorization, body);
        var participant = event.getParticipant();
        var sessionId = parseId(event.getRoom().getName(), "session-");
        var userId = parseId(participant.getIdentity(), "member-");
        if (sessionId == null || userId == null) {
            return;
        }

        var reservationId = parseReservationId(participant.getMetadata());
        switch (event.getEvent()) {
            case "participant_joined" -> {
                if (reservationId == null || !confirm(userId, sessionId, reservationId)) {
                    rooms.disconnect(sessionId, userId, participant.getSid());
                }
            }
            case "participant_left", "participant_connection_aborted" -> {
                if (reservationId == null) {
                    return;
                }
                switch (participant.getDisconnectReason()) {
                    case PARTICIPANT_REMOVED, ROOM_DELETED, ROOM_CLOSED ->
                            seats.releaseReservation(userId, sessionId, reservationId);
                    default -> seats.holdReservation(userId, sessionId, reservationId);
                }
            }
        }
    }

    private WebhookEvent verify(String authorization, String body) {
        if (receiver == null) {
            throw SessionErrorCode.LIVE_UNAVAILABLE.failure();
        }
        if (authorization == null || authorization.isBlank() || body == null || body.isBlank()) {
            throw SessionErrorCode.INVALID_LIVE_SIGNATURE.failure();
        }
        try {
            return receiver.receive(body, authorization);
        } catch (Exception e) {
            throw SessionErrorCode.INVALID_LIVE_SIGNATURE.failure();
        }
    }

    private boolean confirm(long userId, long sessionId, UUID reservationId) {
        var studyId = sessions.findStudyId(sessionId);
        if (studyId.isEmpty()) {
            return false;
        }
        try {
            return seats.confirmReservation(userId, studyId.get(), sessionId, reservationId);
        } catch (BizException e) {
            return false;
        }
    }

    private static Long parseId(String value, String prefix) {
        if (!value.startsWith(prefix)) {
            return null;
        }
        try {
            long id = Long.parseLong(value, prefix.length(), value.length(), 10);
            return id > 0 && value.equals(prefix + id) ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static UUID parseReservationId(String metadata) {
        try {
            var id = UUID.fromString(metadata);
            return id.toString().equalsIgnoreCase(metadata) ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
