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
            seats.releaseMember(sessionId, userId);
            tasks.enqueueMember(sessionId, userId);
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
                disconnectMember(task.sessionId(), task.userId());
            }
            tasks.complete(task.id());
        } catch (RuntimeException failure) {
            log.warn("화상 연결 끊기 실패: sessionId={}, userId={}, error={}",
                    task.sessionId(), task.userId(), failure.toString());
            try {
                tasks.retryLater(task.id());
            } catch (RuntimeException dbFailure) {
                log.warn("화상 연결 끊기 재시도 시간 변경 실패: sessionId={}, userId={}, error={}",
                        task.sessionId(), task.userId(), dbFailure.toString());
            }
        }
    }

    private void disconnectMember(long sessionId, long userId) {
        rooms.findConnection(sessionId, userId).ifPresent(connection -> {
            // 조회 중에 다시 입장했을 수 있어 응답을 받은 뒤 현재 예약을 확인한다.
            var reservation = seats.findReservation(sessionId, userId);
            if (reservation.isEmpty() || !reservation.get().toString().equalsIgnoreCase(connection.reservationId())) {
                rooms.disconnect(sessionId, userId, connection.sid());
            }
        });
    }
}
