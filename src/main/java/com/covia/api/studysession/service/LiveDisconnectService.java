package com.covia.api.studysession.service;

import com.covia.api.study.api.StudyLiveAccess;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.repository.LiveDisconnectTasks.Task;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.StudySessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;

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
            boolean released = seats.releaseMember(sessionId, userId);
            if (released || rooms.isConfigured()) {
                tasks.enqueueMember(sessionId, userId);
            }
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
            if (tryDisconnect(task.sessionId(), task.userId())) {
                tasks.complete(task.id());
                return;
            }
        } catch (RuntimeException failure) {
            log.warn("화상 연결 끊기 실패: sessionId={}, userId={}", task.sessionId(), task.userId(), failure);
        }
        try {
            tasks.retryLater(task.id());
        } catch (RuntimeException dbFailure) {
            log.warn("화상 연결 끊기 재시도 시간 변경 실패: sessionId={}, userId={}", task.sessionId(), task.userId(), dbFailure);
        }
    }

    private boolean tryDisconnect(long sessionId, Long userId) {
        if (userId == null) {
            rooms.deleteRoom(sessionId);
            return true;
        }
        var connection = rooms.findConnection(sessionId, userId);
        if (connection.isEmpty()) {
            return true;
        }

        // 조회 중에 다시 입장했을 수 있어 응답을 받은 뒤 현재 예약을 확인한다.
        var reservation = seats.findReservation(sessionId, userId);
        if (reservation.isPresent()) {
            var current = reservation.get();
            if (current.id().toString().equalsIgnoreCase(connection.get().reservationId())) {
                return true;
            }
            // LiveKit은 SID 확인과 제거 사이에 접속한 새 기기도 같은 회원으로 보고 끊는다.
            if (current.pending()) {
                return false;
            }
        }
        rooms.disconnect(sessionId, userId, connection.get().sid());
        return true;
    }
}
