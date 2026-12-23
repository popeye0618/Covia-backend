package com.covia.api.studysession.service;

import com.covia.api.global.error.BizException;
import com.covia.api.global.error.CommonErrorCode;
import com.covia.api.studysession.dto.SessionHeaderOut;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.enums.SessionStatus;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.SessionSeatRepository.ConfirmedSeat;
import com.covia.api.studysession.repository.SessionSeatRepository.RecordedConnection;
import com.covia.api.studysession.repository.StudySessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SessionLiveEntryService {

    private static final Duration RESERVATION_TTL = Duration.ofMinutes(2);
    private final SessionAccess sessionAccess;
    private final StudySessionRepository sessions;
    private final SessionSeatRepository seats;
    private final LiveDisconnectTasks disconnects;

    @Transactional
    public SessionSeatDecision join(long userId, long studyId, long sessionId, boolean recordingConsent,
                                    UUID deviceId, UUID confirmedReservationId) {
        if (deviceId == null) {
            throw new BizException(CommonErrorCode.INVALID_INPUT);
        }
        SessionHeaderOut session = sessionAccess.lockForLiveEntry(userId, studyId, sessionId);

        SessionAccess.requireLiveEntry(session, recordingConsent);
        requireNotBanned(sessionId, userId);

        var room = seats.lockSeats(sessionId);
        var now = seats.nowUtc();
        var ownSeat = room.stream().filter(seat -> Objects.equals(seat.userId(), userId)).findFirst();
        if (ownSeat.isPresent() && ownSeat.get().isReservedAt(now)) {
            var current = ownSeat.get();
            if (deviceId.equals(current.deviceId())) {
                if (current.expiresAt() == null) {
                    return new SessionSeatDecision.Connected(current.reservationId());
                }
                return new SessionSeatDecision.Reserved(current.reservationId(), current.expiresAt().toInstant(ZoneOffset.UTC));
            }
            if (!current.reservationId().equals(confirmedReservationId)) {
                return new SessionSeatDecision.SwitchRequired(current.reservationId());
            }
        } else if (confirmedReservationId != null) {
            throw SessionErrorCode.RESERVATION_EXPIRED.failure();
        }

        var target = ownSeat.orElseGet(() -> room.stream().filter(seat -> !seat.isReservedAt(now))
                .findFirst().orElseThrow(SessionErrorCode.ROOM_FULL::failure));
        var reservationId = UUID.randomUUID();
        var expiresAt = now.plus(RESERVATION_TTL);
        seats.reserve(sessionId, target.seatNo(), userId, deviceId, reservationId, expiresAt);
        // 참가 알림을 놓치면 만료된 자리를 다른 회원이 가져가도 옛 연결이 남을 수 있다.
        disconnects.enqueueMember(sessionId, userId);
        return new SessionSeatDecision.Reserved(reservationId, expiresAt.toInstant(ZoneOffset.UTC));
    }

    @Transactional
    public void leave(long userId, long studyId, long sessionId, UUID reservationId) {
        sessionAccess.lockForLiveEntry(userId, studyId, sessionId);
        if (seats.release(sessionId, userId, reservationId)) {
            disconnects.enqueueMember(sessionId, userId);
        }
    }

    @Transactional
    public boolean confirmReservation(long userId, long studyId, long sessionId, UUID reservationId, long joinedAtMs) {
        return confirmReservation(userId, studyId, sessionId, reservationId, joinedAtMs, false);
    }

    @Transactional
    boolean confirmListedParticipant(long userId, long studyId, long sessionId, UUID reservationId, long joinedAtMs) {
        return confirmReservation(userId, studyId, sessionId, reservationId, joinedAtMs, true);
    }

    private boolean confirmReservation(long userId, long studyId, long sessionId, UUID reservationId, long joinedAtMs,
                                       boolean fromList) {
        var session = sessionAccess.lockForLiveEntry(userId, studyId, sessionId);
        if (session.status() != SessionStatus.IN_PROGRESS) {
            return false;
        }
        requireNotBanned(sessionId, userId);
        return seats.confirm(sessionId, userId, reservationId, joinedAtMs, fromList);
    }

    @Transactional
    public boolean holdReservation(long userId, long sessionId, UUID reservationId, long joinedAtMs) {
        return seats.hold(sessionId, userId, reservationId, joinedAtMs);
    }

    @Transactional
    public boolean holdMissing(ConfirmedSeat seat) {
        return seats.holdIfUnchanged(seat);
    }

    public Optional<RecordedConnection> findRecordedConnection(long userId, long sessionId, UUID reservationId) {
        return seats.findRecordedConnection(sessionId, userId, reservationId);
    }

    @Transactional
    public boolean releaseReservation(long userId, long sessionId, UUID reservationId, long joinedAtMs) {
        return seats.release(sessionId, userId, reservationId, joinedAtMs);
    }

    private void requireNotBanned(long sessionId, long userId) {
        if (sessions.isEntryBanned(sessionId, userId)) {
            throw SessionErrorCode.ENTRY_BANNED.failure();
        }
    }
}
