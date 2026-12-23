package com.covia.api.studysession.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.repository.LiveDisconnectTasks.Task;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.SessionSeatRepository.Reservation;
import com.covia.api.studysession.repository.StudySessionRepository;
import com.covia.api.studysession.service.LiveRoomClient.Connection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;

import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LiveDisconnectServiceTest {
    private static final long SESSION = 7303;
    private static final long USER = 4111;
    private static final long OTHER_SESSION = 7304;
    private static final long OTHER_USER = 4112;
    private static final UUID RESERVATION = UUID.randomUUID();
    private static final String SID = "PA_CYMyxsdk7oaa";
    private static final String OTHER_SID = "PA_9mQw3TzXbR2e";
    private static final Task MEMBER_TASK = new Task(1, SESSION, USER);
    private static final Task ROOM_TASK = new Task(2, SESSION, null);
    private static final Task OTHER_MEMBER_TASK = new Task(3, OTHER_SESSION, OTHER_USER);
    private static final Task OTHER_ROOM_TASK = new Task(4, OTHER_SESSION, null);

    private final StudySessionRepository sessions = mock(StudySessionRepository.class);
    private final SessionSeatRepository seats = mock(SessionSeatRepository.class);
    private final LiveDisconnectTasks tasks = mock(LiveDisconnectTasks.class);
    private final LiveRoomClient rooms = mock(LiveRoomClient.class);
    private final LiveDisconnectService service = new LiveDisconnectService(sessions, seats, tasks, rooms);

    @BeforeEach
    void liveKitIsConfigured() {
        when(rooms.isConfigured()).thenReturn(true);
    }

    /** 작업이 밀린 사이 다시 입장한 회원의 연결이다. */
    @Test
    void connectionOfTheCurrentSeatIsKept() {
        due(MEMBER_TASK);
        seated(RESERVATION);
        connected(RESERVATION.toString());

        service.processDue();

        verify(rooms, never()).disconnect(anyLong(), anyLong(), any());
        verify(tasks).complete(MEMBER_TASK.id());
    }

    static Stream<Arguments> connectionsWithoutASeat() {
        return Stream.of(
                Arguments.of("자리 없음", null, RESERVATION.toString()),
                Arguments.of("다른 예약으로 바뀜", UUID.randomUUID(), RESERVATION.toString()),
                Arguments.of("예약 ID가 아닌 metadata", RESERVATION, "R5"),
                Arguments.of("빈 metadata", RESERVATION, ""),
                Arguments.of("자리도 예약 ID도 없음", null, "R5"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("connectionsWithoutASeat")
    void connectionThatDoesNotBelongToTheCurrentSeatIsRemoved(String description, UUID seat, String metadata) {
        due(MEMBER_TASK);
        seated(seat);
        connected(metadata);

        service.processDue();

        verify(rooms).disconnect(SESSION, USER, SID);
        verify(tasks).complete(MEMBER_TASK.id());
    }

    /** 새 예약으로 접속하는 중이다. 확인과 제거 사이에 접속하면 새 연결이 끊길 수 있어 나중에 다시 확인한다. */
    @Test
    void oldConnectionIsCheckedAgainLaterWhileTheMemberIsConnectingWithANewReservation() {
        due(MEMBER_TASK);
        when(seats.findReservation(SESSION, USER)).thenReturn(Optional.of(new Reservation(UUID.randomUUID(), true)));
        connected(RESERVATION.toString());

        service.processDue();

        verify(rooms, never()).disconnect(anyLong(), anyLong(), any());
        verify(tasks, never()).complete(MEMBER_TASK.id());
        verify(tasks).retryLater(MEMBER_TASK.id());
    }

    @Test
    void memberWhoIsNotConnectedNeedsNoRemoval() {
        due(MEMBER_TASK);
        when(rooms.findConnection(SESSION, USER)).thenReturn(Optional.empty());

        service.processDue();

        verify(rooms, never()).disconnect(anyLong(), anyLong(), any());
        verify(tasks).complete(MEMBER_TASK.id());
    }

    @Test
    void taskWithoutAMemberDeletesTheRoom() {
        due(ROOM_TASK);

        service.processDue();

        verify(rooms).deleteRoom(SESSION);
        verify(tasks).complete(ROOM_TASK.id());
    }

    private enum Failure { LOOKUP, SEAT, REMOVAL, ROOM_DELETION }

    /** 재시도 시각 변경까지 실패하면 작업은 그대로 남아 다음 실행에서 처리된다. */
    @ParameterizedTest
    @EnumSource
    void failedTaskIsPostponedAndTheOthersAreStillProcessed(Failure failure) {
        var failed = failure == Failure.ROOM_DELETION ? ROOM_TASK : MEMBER_TASK;
        due(failed, OTHER_MEMBER_TASK, OTHER_ROOM_TASK);
        seated(null);
        connected(RESERVATION.toString());
        when(rooms.findConnection(OTHER_SESSION, OTHER_USER))
                .thenReturn(Optional.of(new Connection(OTHER_SID, UUID.randomUUID().toString())));
        fail(failure);
        doThrow(new CannotAcquireLockException("DB 오류")).when(tasks).retryLater(failed.id());

        service.processDue();

        verify(tasks).retryLater(failed.id());
        verify(tasks, never()).complete(failed.id());
        verify(rooms).disconnect(OTHER_SESSION, OTHER_USER, OTHER_SID);
        verify(rooms).deleteRoom(OTHER_SESSION);
        for (var other : List.of(OTHER_MEMBER_TASK, OTHER_ROOM_TASK)) {
            verify(tasks).complete(other.id());
            verify(tasks, never()).retryLater(other.id());
        }
    }

    @Test
    void failureToCompleteATaskDoesNotStopTheOthers() {
        due(ROOM_TASK, OTHER_ROOM_TASK);
        doThrow(new CannotAcquireLockException("DB 오류")).when(tasks).complete(ROOM_TASK.id());

        service.processDue();

        verify(rooms).deleteRoom(OTHER_SESSION);
        verify(tasks).complete(OTHER_ROOM_TASK.id());
    }

    /** 감싼 예외의 메시지는 모두 같으므로 원인까지 있어야 연결 거절과 시간 초과를 구분한다. */
    @Test
    void failureIsLoggedWithTheSessionTheMemberAndTheCause() {
        due(MEMBER_TASK);
        when(rooms.findConnection(SESSION, USER)).thenThrow(
                new UncheckedIOException("LiveKit 요청 실패", new ConnectException("Connection refused")));
        var logger = (Logger) LoggerFactory.getLogger(LiveDisconnectService.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            service.processDue();
        } finally {
            logger.detachAppender(logs);
        }

        assertThat(logs.list).filteredOn(event -> event.getLevel() == Level.WARN)
                .anySatisfy(event -> {
                    assertThat(event.getFormattedMessage()).contains(String.valueOf(SESSION), String.valueOf(USER));
                    assertThat(event.getFormattedMessage() + ThrowableProxyUtil.asString(event.getThrowableProxy()))
                            .contains("ConnectException", "Connection refused");
                });
    }

    @Test
    void withoutSettingsTheTasksAreLeftAsTheyAre() {
        when(rooms.isConfigured()).thenReturn(false);
        due(MEMBER_TASK, ROOM_TASK);

        service.processDue();

        verify(rooms, never()).findConnection(anyLong(), anyLong());
        verify(rooms, never()).deleteRoom(anyLong());
        verify(tasks, never()).complete(anyLong());
        verify(tasks, never()).retryLater(anyLong());
    }

    private void due(Task... due) {
        when(tasks.findDue()).thenReturn(List.of(due));
    }

    private void seated(UUID reservationId) {
        when(seats.findReservation(SESSION, USER))
                .thenReturn(Optional.ofNullable(reservationId).map(id -> new Reservation(id, false)));
    }

    private void connected(String metadata) {
        when(rooms.findConnection(SESSION, USER)).thenReturn(Optional.of(new Connection(SID, metadata)));
    }

    private void fail(Failure failure) {
        var error = new IllegalStateException("요청 실패");
        switch (failure) {
            case LOOKUP -> when(rooms.findConnection(SESSION, USER)).thenThrow(error);
            case SEAT -> when(seats.findReservation(SESSION, USER)).thenThrow(new CannotAcquireLockException("DB 오류"));
            case REMOVAL -> doThrow(error).when(rooms).disconnect(SESSION, USER, SID);
            case ROOM_DELETION -> doThrow(error).when(rooms).deleteRoom(SESSION);
        }
    }
}
