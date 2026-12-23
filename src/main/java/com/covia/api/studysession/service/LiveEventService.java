package com.covia.api.studysession.service;

import com.covia.api.global.error.BizException;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.SessionSeatRepository.RecordedConnection;
import com.covia.api.studysession.repository.SessionSeatRepository.SeatSnapshot;
import com.covia.api.studysession.repository.StudySessionRepository;
import com.covia.api.studysession.service.LiveRoomClient.Connection;
import io.livekit.server.WebhookReceiver;
import livekit.LivekitWebhook.WebhookEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class LiveEventService {
    enum JoinResult { CONFIRMED, IGNORED, DISCONNECT_REQUESTED }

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
        var sessionId = LiveKitNames.parseSessionId(event.getRoom().getName());
        var connection = LiveKitNames.parseConnection(participant.getIdentity());
        if (sessionId == null || connection == null) {
            return;
        }

        long userId = connection.userId();
        var reservationId = connection.reservationId();
        long joinedAtMs = participant.getJoinedAtMs();
        switch (event.getEvent()) {
            case "participant_joined" -> participantJoined(sessionId, connection, participant.getSid(), joinedAtMs, null);
            case "participant_left", "participant_connection_aborted" -> {
                switch (participant.getDisconnectReason()) {
                    case PARTICIPANT_REMOVED, ROOM_DELETED, ROOM_CLOSED ->
                            seats.releaseReservation(userId, sessionId, reservationId, joinedAtMs);
                    default -> seats.holdReservation(userId, sessionId, reservationId, joinedAtMs);
                }
            }
        }
    }

    JoinResult participantJoined(long sessionId, Connection connection, String sid, long joinedAtMs, SeatSnapshot heldBefore) {
        long userId = connection.userId();
        var reservationId = connection.reservationId();
        boolean rejected = false;
        try {
            if (confirm(userId, sessionId, reservationId, joinedAtMs, heldBefore)) {
                return JoinResult.CONFIRMED;
            }
        } catch (BizException e) {
            rejected = true;
        }

        // 잠금이 풀린 뒤 다른 서버가 같은 접속을 확정하거나 다시 맡아 뒀을 수 있다.
        RecordedConnection current;
        boolean sameHold = false;
        if (heldBefore == null) {
            current = seats.findRecordedConnection(userId, sessionId, reservationId).orElse(null);
        } else {
            var seat = seats.reread(heldBefore).orElse(null);
            current = seat == null ? null : seat.recordedConnection();
            sameHold = heldBefore.equals(seat);
        }
        if (current != null) {
            if (!rejected && current.confirmedAt(joinedAtMs)) {
                return JoinResult.CONFIRMED;
            }
            if (!current.confirmed() && current.blocksUpdate(joinedAtMs, sameHold)) {
                return JoinResult.IGNORED;
            }
        }
        rooms.disconnect(sessionId, connection, sid);
        return JoinResult.DISCONNECT_REQUESTED;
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

    private boolean confirm(long userId, long sessionId, UUID reservationId, long joinedAtMs, SeatSnapshot heldBefore) {
        var studyId = sessions.findStudyId(sessionId);
        if (studyId.isEmpty()) {
            return false;
        }
        return heldBefore == null
                ? seats.confirmReservation(userId, studyId.get(), sessionId, reservationId, joinedAtMs)
                : seats.confirmReservation(userId, studyId.get(), sessionId, reservationId, joinedAtMs, heldBefore);
    }
}
