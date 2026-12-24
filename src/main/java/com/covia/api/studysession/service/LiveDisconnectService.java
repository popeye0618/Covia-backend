package com.covia.api.studysession.service;

import com.covia.api.study.api.StudyLiveAccess;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.repository.LiveDisconnectTasks.Task;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.StudySessionRepository;
import com.covia.api.studysession.service.LiveRoomClient.Connection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class LiveDisconnectService implements StudyLiveAccess {
    private final StudySessionRepository sessions;
    private final SessionSeatRepository seats;
    private final LiveDisconnectTasks tasks;
    private final LiveRoomClient rooms;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void leave(long userId, Collection<Long> studyIds) {
        for (long sessionId : sessions.lockLiveSessions(studyIds)) {
            releaseMember(sessionId, userId);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void releaseMember(long sessionId, long userId) {
        var reservation = seats.releaseMember(sessionId, userId);
        if (reservation.isPresent() || rooms.isConfigured()) {
            tasks.enqueueMember(sessionId, userId, reservation.orElse(null));
        }
    }

    @Scheduled(fixedDelay = 1000)
    public void processDue() {
        if (!rooms.isConfigured()) {
            return;
        }
        tasks.findDue().forEach(this::process);
    }

    private void process(Task task) {
        try {
            if (task.userId() == null) {
                rooms.deleteRoom(task.sessionId());
            } else {
                disconnectMember(task.sessionId(), task.userId(), task.reservationId());
            }
            tasks.complete(task.id());
            return;
        } catch (RuntimeException failure) {
            log.warn("화상 연결 끊기 실패: sessionId={}, userId={}", task.sessionId(), task.userId(), failure);
        }
        try {
            tasks.retryLater(task.id());
        } catch (RuntimeException dbFailure) {
            log.warn("화상 연결 끊기 재시도 시간 변경 실패: sessionId={}, userId={}", task.sessionId(), task.userId(), dbFailure);
        }
    }

    private void disconnectMember(long sessionId, long userId, UUID reservationId) {
        var connections = new LinkedHashSet<Connection>();
        for (var connection : rooms.listConnections(sessionId)) {
            if (connection.userId() == userId) {
                connections.add(connection);
            }
        }
        // 목록에 없는 예약도 내보내야 이미 발급된 토큰이 무효가 된다.
        if (reservationId != null) {
            connections.add(new Connection(userId, reservationId));
        }
        if (connections.isEmpty()) {
            return;
        }

        // 조회 중에 다시 입장했을 수 있어 응답을 받은 뒤 현재 예약을 확인한다.
        var current = seats.findReservation(sessionId, userId).orElse(null);
        for (var connection : connections) {
            if (!connection.reservationId().equals(current)) {
                rooms.remove(sessionId, connection);
            }
        }
    }
}
