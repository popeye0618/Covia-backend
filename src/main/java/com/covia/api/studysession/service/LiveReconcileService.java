package com.covia.api.studysession.service;

import com.covia.api.studysession.enums.SessionStatus;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.SessionSeatRepository.SeatSnapshot;
import com.covia.api.studysession.repository.StudySessionRepository;
import com.covia.api.studysession.service.LiveEventService.JoinResult;
import com.covia.api.studysession.service.LiveRoomClient.Connection;
import com.covia.api.studysession.service.LiveRoomClient.Participant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class LiveReconcileService {
    private final LiveRoomClient rooms;
    private final StudySessionRepository sessions;
    private final SessionSeatRepository seats;
    private final SessionLiveEntryService liveEntry;
    private final LiveEventService events;

    @Scheduled(fixedDelay = 30000)
    public void reconcile() {
        if (!rooms.isConfigured()) {
            return;
        }

        // 목록 조회 중에 다른 서버가 확정하거나 맡아 둔 자리를 구분하려고 먼저 읽는다.
        var before = new HashMap<Long, Map<Connection, SeatSnapshot>>();
        var sessionIds = new HashSet<Long>();
        for (var seat : seats.findConfirmedAndHeld()) {
            var connection = new Connection(seat.userId(), seat.reservationId());
            before.computeIfAbsent(seat.sessionId(), id -> new HashMap<>()).put(connection, seat);
            if (seat.confirmed()) {
                sessionIds.add(seat.sessionId());
            }
        }
        try {
            sessionIds.addAll(rooms.listSessionIds());
        } catch (RuntimeException failure) {
            log.warn("LiveKit 방 목록 조회 실패", failure);
            return;
        }

        for (long sessionId : sessionIds) {
            try {
                reconcileSession(sessionId, before.computeIfAbsent(sessionId, id -> new HashMap<>()));
            } catch (RuntimeException failure) {
                log.warn("화상 회차 보정 실패: sessionId={}", sessionId, failure);
            }
        }
    }

    private void reconcileSession(long sessionId, Map<Connection, SeatSnapshot> missing) {
        var status = sessions.findStatus(sessionId);
        if (status.isEmpty()) {
            return;
        }
        if (status.get() == SessionStatus.ENDED) {
            rooms.deleteRoom(sessionId);
            log.info("종료된 회차의 화상 방 삭제 처리: sessionId={}", sessionId);
            return;
        }

        for (var participant : rooms.listParticipants(sessionId)) {
            var seat = missing.remove(participant.connection());
            if (!participant.active() || (seat != null && seat.recordedConnection().confirmedAt(participant.joinedAtMs()))) {
                continue;
            }
            reconcileParticipant(sessionId, participant, seat != null && !seat.confirmed() ? seat : null);
        }
        missing.values().stream().filter(SeatSnapshot::confirmed).forEach(this::holdMissing);
    }

    private void reconcileParticipant(long sessionId, Participant participant, SeatSnapshot heldBefore) {
        var connection = participant.connection();
        try {
            var result = events.participantJoined(sessionId, connection, participant.sid(), participant.joinedAtMs(), heldBefore);
            if (result == JoinResult.CONFIRMED) {
                log.info("화상 자리 확정: sessionId={}, userId={}", sessionId, connection.userId());
            } else if (result == JoinResult.DISCONNECT_REQUESTED) {
                log.info("자리를 확정하지 못한 화상 참가자 확인: sessionId={}, userId={}", sessionId, connection.userId());
            }
        } catch (RuntimeException failure) {
            log.warn("화상 참가자 보정 실패: sessionId={}, userId={}", sessionId, connection.userId(), failure);
        }
    }

    private void holdMissing(SeatSnapshot seat) {
        try {
            if (liveEntry.holdMissing(seat)) {
                log.info("화상 자리 2분간 유지: sessionId={}, userId={}", seat.sessionId(), seat.userId());
            }
        } catch (RuntimeException failure) {
            log.warn("화상 자리 유지 실패: sessionId={}, userId={}", seat.sessionId(), seat.userId(), failure);
        }
    }
}
