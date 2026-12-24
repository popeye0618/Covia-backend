package com.covia.api.studysession.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.repository.LiveDisconnectTasks.Task;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.StudySessionRepository;
import com.covia.api.studysession.service.LiveRoomClient.Connection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;

import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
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
    private static final Connection CONNECTION = new Connection(USER, UUID.randomUUID());
    private static final Connection SECOND_CONNECTION = new Connection(USER, UUID.randomUUID());
    private static final Connection THIRD_CONNECTION = new Connection(USER, UUID.randomUUID());
    private static final Connection OTHER_CONNECTION = new Connection(OTHER_USER, UUID.randomUUID());
    private static final Task MEMBER_TASK = new Task(1, SESSION, USER, null);
    private static final Task ROOM_TASK = new Task(2, SESSION, null, null);
    private static final Task OTHER_MEMBER_TASK = new Task(3, OTHER_SESSION, OTHER_USER, null);
    private static final Task OTHER_ROOM_TASK = new Task(4, OTHER_SESSION, null, null);
    /** CONNECTION의 예약이 자리에서 빠지면서 남긴 작업. */
    private static final Task RESERVATION_TASK = new Task(5, SESSION, USER, CONNECTION.reservationId());
    private static final List<List<Connection>> OLD_CONNECTIONS = List.of(
            List.of(), List.of(SECOND_CONNECTION), List.of(CONNECTION), List.of(CONNECTION, SECOND_CONNECTION));
    private static final List<Connection> REMOVED_CONNECTIONS = List.of(SECOND_CONNECTION, THIRD_CONNECTION, CONNECTION);

    private final StudySessionRepository sessions = mock(StudySessionRepository.class);
    private final SessionSeatRepository seats = mock(SessionSeatRepository.class);
    private final LiveDisconnectTasks tasks = mock(LiveDisconnectTasks.class);
    private final LiveRoomClient rooms = mock(LiveRoomClient.class);
    private final LiveDisconnectService service = new LiveDisconnectService(sessions, seats, tasks, rooms);

    @BeforeEach
    void liveKitIsConfigured() {
        when(rooms.isConfigured()).thenReturn(true);
    }

    /** 다시 입장했거나 기기를 바꾼 회원은 옛 연결과 현재 연결이 함께 남아 있을 수 있다. */
    @Test
    void everyConnectionOfTheMemberExceptTheCurrentSeatsIsRemoved() {
        var current = new Connection(USER, UUID.randomUUID());
        due(MEMBER_TASK);
        seated(current.reservationId());
        connected(CONNECTION, OTHER_CONNECTION, current, SECOND_CONNECTION);

        service.processDue();

        assertThat(removals()).containsExactlyInAnyOrder(CONNECTION, SECOND_CONNECTION);
        verify(tasks).complete(MEMBER_TASK.id());
    }

    @Test
    void everyConnectionOfAMemberWithoutASeatIsRemoved() {
        due(MEMBER_TASK);
        seated(null);
        connected(CONNECTION, OTHER_CONNECTION, SECOND_CONNECTION);

        service.processDue();

        assertThat(removals()).containsExactlyInAnyOrder(CONNECTION, SECOND_CONNECTION);
        verify(tasks).complete(MEMBER_TASK.id());
    }

    /** 접속하지 않은 사람도 예약의 토큰으로 다시 접속할 수 있다. 내보내기를 요청해야 토큰이 무효가 된다. */
    @ParameterizedTest
    @FieldSource("OLD_CONNECTIONS")
    void reservationOfTheTaskIsRemovedOnceWhetherOrNotItIsConnected(List<Connection> old) {
        var current = new Connection(USER, UUID.randomUUID());
        var connections = new ArrayList<>(old);
        connections.addAll(List.of(current, OTHER_CONNECTION));
        due(RESERVATION_TASK);
        seated(current.reservationId());
        when(rooms.listConnections(SESSION)).thenReturn(connections);

        service.processDue();

        var expected = new HashSet<>(old);
        expected.add(CONNECTION);
        assertThat(removals()).containsExactlyInAnyOrderElementsOf(expected);
        verify(tasks).complete(RESERVATION_TASK.id());
    }

    /** 생기지 않아야 하는 작업이지만, 내보내면 정상 회원이 끊기고 그 예약으로는 다시 접속할 수 없다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void reservationOfTheTaskIsKeptIfItIsTheCurrentSeats(boolean connected) {
        due(RESERVATION_TASK);
        seated(CONNECTION.reservationId());
        connected(connected ? new Connection[]{CONNECTION} : new Connection[0]);

        service.processDue();

        assertThat(removals()).isEmpty();
        verify(tasks).complete(RESERVATION_TASK.id());
    }

    /** 몇 번째 제거가 실패하든 작업을 완료하면 연결이나 토큰이 남는다. CONNECTION은 목록에 없고 작업에만 있다. */
    @ParameterizedTest
    @FieldSource("REMOVED_CONNECTIONS")
    void taskRemainsIfAnyOfTheReservationsCannotBeRemoved(Connection failing) {
        due(RESERVATION_TASK);
        seated(null);
        connected(SECOND_CONNECTION, THIRD_CONNECTION);
        doThrow(new IllegalStateException("요청 실패")).when(rooms).remove(SESSION, failing);

        service.processDue();

        verify(tasks, never()).complete(RESERVATION_TASK.id());
        verify(tasks).retryLater(RESERVATION_TASK.id());
    }

    @Test
    void memberWhoIsNotConnectedNeedsNoRemovalIfTheTaskHasNoReservation() {
        due(MEMBER_TASK);
        connected(OTHER_CONNECTION);

        service.processDue();

        assertThat(removals()).isEmpty();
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
    void failureToPostponeAFailedTaskDoesNotStopTheOthers(Failure failure) {
        var failed = failure == Failure.ROOM_DELETION ? ROOM_TASK : MEMBER_TASK;
        due(failed, OTHER_MEMBER_TASK, OTHER_ROOM_TASK);
        seated(null);
        connected(CONNECTION);
        when(rooms.listConnections(OTHER_SESSION)).thenReturn(List.of(OTHER_CONNECTION));
        fail(failure);
        doThrow(new CannotAcquireLockException("DB 오류")).when(tasks).retryLater(failed.id());

        service.processDue();

        verify(tasks).retryLater(failed.id());
        verify(tasks, never()).complete(failed.id());
        verify(rooms).remove(OTHER_SESSION, OTHER_CONNECTION);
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
        when(rooms.listConnections(SESSION)).thenThrow(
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

        verify(rooms, never()).listConnections(anyLong());
        verify(rooms, never()).deleteRoom(anyLong());
        verify(tasks, never()).complete(anyLong());
        verify(tasks, never()).retryLater(anyLong());
    }

    private void due(Task... due) {
        when(tasks.findDue()).thenReturn(List.of(due));
    }

    private void seated(UUID reservationId) {
        when(seats.findReservation(SESSION, USER)).thenReturn(Optional.ofNullable(reservationId));
    }

    private void connected(Connection... connections) {
        when(rooms.listConnections(SESSION)).thenReturn(List.of(connections));
    }

    /** 이 회차에서 제거를 요청한 연결. */
    private List<Connection> removals() {
        var removed = ArgumentCaptor.forClass(Connection.class);
        verify(rooms, atLeast(0)).remove(eq(SESSION), removed.capture());
        return removed.getAllValues();
    }

    private void fail(Failure failure) {
        var error = new IllegalStateException("요청 실패");
        switch (failure) {
            case LOOKUP -> when(rooms.listConnections(SESSION)).thenThrow(error);
            case SEAT -> when(seats.findReservation(SESSION, USER)).thenThrow(new CannotAcquireLockException("DB 오류"));
            case REMOVAL -> doThrow(error).when(rooms).remove(SESSION, CONNECTION);
            case ROOM_DELETION -> doThrow(error).when(rooms).deleteRoom(SESSION);
        }
    }
}
