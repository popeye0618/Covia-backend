package com.covia.api.studysession.service;

import com.covia.api.studysession.enums.SessionStatus;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.SessionSeatRepository.ConfirmedSeat;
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
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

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

        // 목록 조회 중에 새로 확정된 자리를 비우지 않도록 먼저 읽는다.
        var confirmed = seats.findConfirmed().stream().collect(Collectors.groupingBy(ConfirmedSeat::sessionId));
        var sessionIds = new HashSet<>(confirmed.keySet());
        try {
            sessionIds.addAll(rooms.listSessionIds());
        } catch (RuntimeException failure) {
            log.warn("LiveKit 방 목록 조회 실패", failure);
            return;
        }

        for (long sessionId : sessionIds) {
            try {
                reconcileSession(sessionId, confirmed.getOrDefault(sessionId, List.of()));
            } catch (RuntimeException failure) {
                log.warn("화상 회차 보정 실패: sessionId={}", sessionId, failure);
            }
        }
    }

    private void reconcileSession(long sessionId, List<ConfirmedSeat> confirmed) {
        var status = sessions.findStatus(sessionId);
        if (status.isEmpty()) {
            return;
        }
        if (status.get() == SessionStatus.ENDED) {
            rooms.deleteRoom(sessionId);
            log.info("종료된 회차의 화상 방 삭제 처리: sessionId={}", sessionId);
            return;
        }

        var missing = new HashMap<Connection, ConfirmedSeat>();
        for (var seat : confirmed) {
            missing.put(new Connection(seat.userId(), seat.reservationId()), seat);
        }
        for (var participant : rooms.listParticipants(sessionId)) {
            var seat = missing.remove(participant.connection());
            if (!participant.active() || (seat != null && Objects.equals(seat.joinedAtMs(), participant.joinedAtMs()))) {
                continue;
            }
            reconcileParticipant(sessionId, participant);
        }
        missing.values().forEach(this::holdMissing);
    }

    private void reconcileParticipant(long sessionId, Participant participant) {
        var connection = participant.connection();
        try {
            var result = events.participantJoined(sessionId, connection, participant.sid(), participant.joinedAtMs(), true);
            if (result == JoinResult.CONFIRMED) {
                log.info("화상 자리 확정: sessionId={}, userId={}", sessionId, connection.userId());
            } else if (result == JoinResult.DISCONNECT_REQUESTED) {
                log.info("입장 자격이 없는 화상 참가자 확인: sessionId={}, userId={}", sessionId, connection.userId());
            }
        } catch (RuntimeException failure) {
            log.warn("화상 참가자 보정 실패: sessionId={}, userId={}", sessionId, connection.userId(), failure);
        }
    }

    private void holdMissing(ConfirmedSeat seat) {
        try {
            if (liveEntry.holdMissing(seat)) {
                log.info("화상 자리 2분간 유지: sessionId={}, userId={}", seat.sessionId(), seat.userId());
            }
        } catch (RuntimeException failure) {
            log.warn("화상 자리 유지 실패: sessionId={}, userId={}", seat.sessionId(), seat.userId(), failure);
        }
    }
}
