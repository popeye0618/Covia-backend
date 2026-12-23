package com.covia.api.studysession;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.service.LiveEventService;
import com.covia.api.studysession.service.LiveReconcileService;
import com.covia.api.studysession.service.LiveRoomClient;
import com.covia.api.studysession.service.LiveRoomClient.Connection;
import com.covia.api.studysession.service.LiveRoomClient.Participant;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LiveKit의 실제 접속은 {@link #liveKit}에, 서버가 아는 접속은 DB의 자리에 있다. 알림은 {@link #joined}와
 * {@link #left}로 보낼 때만 온다. 보정은 DB의 모든 회차를 다루므로 이 테스트가 만든 회차의 결과만 확인한다.
 */
@SpringBootTest(properties = {
        "app.study-session.start-enabled=true",
        "app.study.lifecycle-enabled=true",
        "app.livekit.url=wss://live.example.test",
        "app.livekit.api-key=" + LiveWebhookApiIntegrationTest.KEY,
        "app.livekit.api-secret=" + LiveWebhookApiIntegrationTest.SECRET
})
// 예약 실행이 끼어들면 비교하는 순서를 정할 수 없으므로 멈추고 직접 실행한다.
@MockitoBean(types = TaskScheduler.class)
class LiveReconcileIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transactions;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired LiveEventService events;
    @Autowired LiveReconcileService reconciler;
    @Autowired BeanFactory beans;
    @MockitoBean LiveRoomClient rooms;
    private LiveFixture fixture;
    private long leader;
    private long member;
    private long study;
    private long session;
    private final Map<Long, List<Participant>> liveKit = new ConcurrentHashMap<>();
    /** 받은 LiveKit 요청과, 그 요청을 보내는 동안 DB 연결이나 트랜잭션을 잡고 있었는지. */
    private final Map<String, Boolean> holdingDatabase = new ConcurrentHashMap<>();

    @BeforeEach
    void prepare() {
        fixture = new LiveFixture(beans);
        leader = fixture.leader;
        study = fixture.createStudy();
        member = fixture.addMember(study);
        session = fixture.startSession(study);

        when(rooms.isConfigured()).thenReturn(true);
        when(rooms.listSessionIds()).thenAnswer(call -> {
            requested("listSessionIds");
            return List.copyOf(liveKit.keySet());
        });
        when(rooms.listParticipants(anyLong())).thenAnswer(call -> {
            requested("listParticipants");
            return participants(call.getArgument(0));
        });
        doAnswer(call -> {
            requested("disconnect");
            liveKit.getOrDefault(call.<Long>getArgument(0), new CopyOnWriteArrayList<>()).removeIf(participant ->
                    participant.connection().equals(call.getArgument(1)) && participant.sid().equals(call.getArgument(2)));
            return null;
        }).when(rooms).disconnect(anyLong(), any(), any());
        doAnswer(call -> {
            requested("deleteRoom");
            return liveKit.remove(call.<Long>getArgument(0));
        }).when(rooms).deleteRoom(anyLong());
    }

    @AfterEach
    void clean() {
        fixture.clean();
    }

    /** 확정하지 않으면 예약이 만료돼, 접속해 있는 회원의 자리를 다른 회원이 가져간다. */
    @Test
    void missedJoinIsConfirmedSoThatTheSeatIsNotGivenAwayWhenTheReservationWouldHaveExpired() throws Exception {
        var missed = connectWithoutEvent(member);
        fillOtherSeats();

        reconciler.reconcile();

        assertConfirmed(missed);
        passTwoMinutes();
        assertRoomFull(fixture.addMember(study));
    }

    @Test
    void onlyConnectionsThatCannotBeConfirmedAreRemoved() throws Exception {
        // 만료된 뒤에 접속한 회원과, 그 자리를 가져간 회원이다.
        connectWithoutEvent(member);
        fixture.expireAfterSeconds(session, member, -60);
        var tookTheSeat = connect(leader);
        var oldDevice = connect(fixture.addMember(study));
        var newDevice = switchDevice(oldDevice);
        enterLiveKit(newDevice);
        joined(newDevice);
        var leftTheStudy = connect(fixture.addMember(study));
        studies.leave(leftTheStudy.connection().userId(), study);
        var banned = connectWithoutEvent(fixture.addMember(study));
        db.update("insert into session_entry_bans(session_id, user_id) values (?,?)", session, banned.connection().userId());
        var missed = connectWithoutEvent(fixture.addMember(study));
        var expired = connectWithoutEvent(fixture.addMember(study));
        fixture.expireAfterSeconds(session, expired.connection().userId(), -60);

        reconciler.reconcile();

        assertThat(participants(session)).containsExactlyInAnyOrder(tookTheSeat, newDevice, missed);
        assertConfirmed(tookTheSeat);
        assertConfirmed(newDevice);
        assertConfirmed(missed);
    }

    /** 처리한 시각이 아니라 접속한 시각으로 판단한다. 알림이 늦게 오든 비교가 찾아내든 결과가 같다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void connectionMadeNoLaterThanTheExpiryIsConfirmedEvenWhenProcessedAfterIt(boolean lateEvent) throws Exception {
        var inTime = connectAMinuteAgo(leader);
        var tooLate = connectAMinuteAgo(member);
        fixture.expireAt(session, leader, inTime.joinedAtMs());
        fixture.expireAt(session, member, tooLate.joinedAtMs() - 1);
        var expired = seatOf(tooLate);

        process(lateEvent, inTime, tooLate);

        assertConfirmed(inTime);
        assertThat(seatOf(tooLate)).isEqualTo(expired);
        assertThat(participants(session)).containsExactly(inTime);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void connectionMadeBeforeTheExpiryIsRemovedIfAnotherMemberTookTheSeat(boolean lateEvent) throws Exception {
        var inTime = connectAMinuteAgo(member);
        fixture.expireAt(session, member, inTime.joinedAtMs());
        var tookTheSeat = connect(leader);
        var seats = seats(session);

        process(lateEvent, inTime);

        assertThat(seats(session)).isEqualTo(seats);
        assertThat(participants(session)).containsExactly(tookTheSeat);
    }

    @Test
    void missedLeaveHoldsTheSeatForTwoMinutesAndThenLetsAnotherMemberIn() throws Exception {
        var gone = connect(member);
        fillOtherSeats();
        leaveLiveKit(gone);
        long waiting = fixture.addMember(study);

        var before = utcNow();
        reconciler.reconcile();
        var after = utcNow();

        assertThat(db.queryForObject("select expires_at from session_entry_seats where session_id=? and user_id=?",
                LocalDateTime.class, session, member)).isBetween(before.plusMinutes(2), after.plusMinutes(2));
        assertRoomFull(waiting);

        var held = seats(session);
        reconciler.reconcile();
        assertThat(seats(session)).as("다시 비교해도 맡아 두는 시간은 늘어나지 않는다").isEqualTo(held);

        passTwoMinutes();
        connect(waiting);
        assertThat(seats(session)).extracting("user_id").contains(waiting).doesNotContain(member);
    }

    @Test
    void memberWhoseLeaveWasMissedCanReturnToTheHeldSeat() throws Exception {
        var gone = connect(member);
        fillOtherSeats();
        leaveLiveKit(gone);
        reconciler.reconcile();

        var device = UUID.fromString((String) seatOf(gone).get("device_id"));
        assertThat(liveEntry.join(member, study, session, false, device, null)).isInstanceOfSatisfying(
                SessionSeatDecision.Reserved.class,
                seat -> assertThat(seat.reservationId()).isEqualTo(gone.connection().reservationId()));
        var returned = reconnected(gone);
        enterLiveKit(returned);
        joined(returned);

        assertConfirmed(returned);
        assertThat(participants(session)).contains(returned);
    }

    /** LiveKit이 재시작하면 방 목록이 비고, 없는 방의 참가자 목록도 비어 있다. */
    @Test
    void seatsAreHeldInEverySessionWhoseRoomDisappeared() throws Exception {
        long other = startOtherSession();
        var here = connect(member, session);
        var there = connect(member, other);
        liveKit.clear();

        reconciler.reconcile();

        assertHeld(here, session);
        assertHeld(there, other);
    }

    @Test
    void participantsStillJoiningAreNeitherJudgedNorTreatedAsAbsent() throws Exception {
        var connected = connect(leader);
        leaveLiveKit(connected);
        enterLiveKit(joining(reconnected(connected)));
        enterLiveKit(joining(reserve(member)));
        long leaver = fixture.addMember(study);
        enterLiveKit(joining(reserve(leaver)));
        studies.leave(leaver, study);
        var seats = seats(session);
        var participants = participants(session);

        reconciler.reconcile();

        assertThat(seats(session)).isEqualTo(seats);
        assertThat(participants(session)).isEqualTo(participants);
    }

    /** 끊겼다가 다시 접속하는 동안의 알림을 모두 놓쳤다. */
    @Test
    void newerConnectionOfTheSameReservationReplacesTheOlderOne() throws Exception {
        var older = connect(member);
        var newer = reconnected(older);
        leaveLiveKit(older);
        enterLiveKit(newer);

        reconciler.reconcile();
        assertConfirmed(newer);

        left(older, "PARTICIPANT_REMOVED");
        assertConfirmed(newer);
    }

    @Test
    void oldDeviceLeftInTheRoomDoesNotCountAsTheNewDevice() throws Exception {
        var old = connect(member);
        var current = switchDevice(old);
        joined(current);

        reconciler.reconcile();

        assertHeld(current, session);
        assertThat(participants(session)).isEmpty();
    }

    /** V18 이전에 확정된 자리에는 연결 기록이 없다. */
    @Test
    void seatsConfirmedBeforeConnectionsWereRecordedAreReconciled() throws Exception {
        var present = connect(leader);
        var gone = connect(member);
        db.update("update session_entry_seats set connection_joined_at_ms=null where session_id=?", session);
        leaveLiveKit(gone);

        reconciler.reconcile();

        assertConfirmed(present);
        assertHeld(gone, session);
    }

    private enum Change {
        JOINED, RECONNECTED, DISCONNECTED, REMOVED, SEAT_TAKEN, SWITCHED_DEVICE, LEFT_THE_ROOM, RECONCILED_BY_ANOTHER_SERVER
    }

    static Stream<Arguments> changesDuringTheLookup() {
        return Stream.of(Change.values()).flatMap(change -> Stream.of(true, false)
                .map(listed -> Arguments.of(change, listed)));
    }

    /**
     * 참가자 목록은 바뀌기 직전의 상태다. 목록에 있으면 참가 알림을 놓친 접속이라 확정하려 하고, 없으면 종료 알림을
     * 놓친 접속이라 자리를 맡아 두려 한다. 어느 쪽이든 그사이 바뀐 자리와 접속이 그대로 남아야 한다.
     */
    @ParameterizedTest(name = "{0}, 목록에 있음: {1}")
    @MethodSource("changesDuringTheLookup")
    void changeDuringTheLookupIsNotOverwritten(Change change, boolean listed) throws Exception {
        liveKit.put(session, new CopyOnWriteArrayList<>());
        var connection = reserve(member);
        if (listed) {
            enterLiveKit(connection);
        } else if (change != Change.JOINED) {
            joined(connection);
        }
        var listedBefore = participants(session);
        var changing = new AtomicBoolean();
        var seats = new AtomicReference<List<Map<String, Object>>>();
        var connected = new AtomicReference<List<Participant>>();
        when(rooms.listParticipants(session)).thenAnswer(call -> {
            if (changing.getAndSet(true)) {
                return participants(session);
            }
            connected.set(change(change, connection));
            seats.set(seats(session));
            return listedBefore;
        });

        reconciler.reconcile();

        assertThat(seats.get()).as("조회하는 사이 자리가 바뀌었다").isNotNull();
        assertThat(seats(session)).isEqualTo(seats.get());
        assertThat(participants(session)).isEqualTo(connected.get());
    }

    /** 접속해 있어야 할 참가자를 돌려준다. */
    private List<Participant> change(Change change, Participant connection) throws Exception {
        switch (change) {
            case JOINED -> {
                leaveLiveKit(connection);
                enterLiveKit(connection);
                joined(connection);
                return List.of(connection);
            }
            case RECONNECTED -> {
                var newer = reconnected(connection);
                leaveLiveKit(connection);
                enterLiveKit(newer);
                left(connection, "DUPLICATE_IDENTITY");
                joined(newer);
                return List.of(newer);
            }
            case DISCONNECTED -> {
                leaveLiveKit(connection);
                left(connection, "CONNECTION_TIMEOUT");
            }
            case REMOVED -> {
                leaveLiveKit(connection);
                left(connection, "PARTICIPANT_REMOVED");
            }
            case SEAT_TAKEN -> {
                leaveLiveKit(connection);
                left(connection, "PARTICIPANT_REMOVED");
                return List.of(connect(leader));
            }
            case SWITCHED_DEVICE -> switchDevice(connection);
            case LEFT_THE_ROOM -> liveEntry.leave(member, study, session, connection.connection().reservationId());
            case RECONCILED_BY_ANOTHER_SERVER -> {
                reconciler.reconcile();
                return participants(session);
            }
        }
        return List.of();
    }

    private enum SeatBeforeTheLookup {
        RESERVED, CONFIRMED, CONFIRMED_FOR_AN_OLDER_CONNECTION
    }

    /** 목록을 받은 뒤 처리하기 전에 회원이 나갔고 종료 알림은 오지 않았다. 옛 목록은 지금 접속해 있다는 증거가 아니다. */
    @ParameterizedTest
    @EnumSource
    void oldListDoesNotReviveTheSeatThatAnotherServerHeldMeanwhile(SeatBeforeTheLookup before) throws Exception {
        var gone = switch (before) {
            case RESERVED -> connectWithoutEvent(member);
            case CONFIRMED -> connect(member);
            case CONFIRMED_FOR_AN_OLDER_CONNECTION -> {
                var older = connect(member);
                leaveLiveKit(older);
                var newer = reconnected(older);
                enterLiveKit(newer);
                yield newer;
            }
        };

        var held = reconcileWithTheListFromBefore(() -> leaveAndBeHeldByAnotherServer(gone));

        assertThat(seats(session)).isEqualTo(held);
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    /** 예약과 저장된 접속 시각이 조회 전과 같아, 만료 시각으로만 다시 맡아 둔 것을 안다. */
    @Test
    void oldListDoesNotReviveTheSeatThatWasConfirmedAndHeldAgainMeanwhile() throws Exception {
        var gone = heldAndFoundAgain(member);
        var before = seatOf(gone);

        var held = reconcileWithTheListFromBefore(() -> {
            leaveAndBeHeldByAnotherServer(gone);
            // 두 번 맡아 둔 간격이 짧아도 구분해야 한다.
            db.update("update session_entry_seats set expires_at=? + interval 1000 microsecond where session_id=? and user_id=?",
                    before.get("expires_at"), session, member);
            assertThat(seatOf(gone)).containsEntry("connection_joined_at_ms", before.get("connection_joined_at_ms"));
        });

        assertThat(seats(session)).isEqualTo(held);
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    /** 조회 전과 같은지 잠그기 전에 확인하면, 잠금을 기다리는 사이 다시 맡아 둔 자리를 되살린다. */
    @Test
    void oldListThatWaitedWhileTheSeatWasHeldAgainDoesNotReviveIt() throws Exception {
        var gone = heldAndFoundAgain(member);
        var held = new AtomicReference<List<Map<String, Object>>>();

        try (var worker = Executors.newSingleThreadExecutor()) {
            var waiting = transactions.execute(status -> {
                db.queryForObject("select id from users where id=? for update", Long.class, member);
                var pending = worker.submit(reconciler::reconcile);
                awaitLockWait(pending);
                // 이 트랜잭션에서 실행되므로 기다리는 비교보다 먼저 자리를 바꾸고 함께 커밋한다.
                leaveAndBeHeldByAnotherServer(gone);
                held.set(seats(session));
                return pending;
            });
            assertThat(waiting).succeedsWithin(Duration.ofSeconds(10));
        }

        assertThat(seats(session)).isEqualTo(held.get());
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    /** 다른 서버가 잘못된 빈 목록을 받아 맡아 뒀다. 회원은 계속 접속해 있다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void memberStillConnectedWhenTheSeatWasHeldMeanwhileIsJudgedByTheNextRun(boolean banned) throws Exception {
        var connected = connectWithoutEvent(member);

        var held = reconcileWithTheListFromBefore(() -> {
            leaveAndBeHeldByAnotherServer(connected);
            enterLiveKit(connected);
            if (banned) {
                db.update("insert into session_entry_bans(session_id, user_id) values (?,?)", session, member);
            }
        });
        assertThat(seats(session)).isEqualTo(held);
        assertThat(participants(session)).containsExactly(connected);

        reconciler.reconcile();
        if (banned) {
            assertThat(participants(session)).isEmpty();
        } else {
            assertConfirmed(connected);
            assertThat(participants(session)).containsExactly(connected);
        }
    }

    @Test
    void sessionWithOnlyUnconfirmedSeatsIsNotLookedUpWithoutARoom() throws Exception {
        left(connect(member), "CONNECTION_TIMEOUT");
        reserve(leader);
        liveKit.remove(session);
        var seats = seats(session);

        reconciler.reconcile();

        verify(rooms, atLeastOnce()).listSessionIds();
        verify(rooms, never()).listParticipants(session);
        assertThat(seats(session)).isEqualTo(seats);
    }

    /** 비교가 맡아 둔 뒤 같은 접속이 다시 목록에 보인다. */
    private Participant heldAndFoundAgain(long userId) throws Exception {
        var participant = connect(userId);
        leaveLiveKit(participant);
        reconciler.reconcile();
        assertHeld(participant, session);
        enterLiveKit(participant);
        return participant;
    }

    /** 다른 서버의 비교가 접속을 확정했고, 회원이 알림 없이 나간 뒤 그다음 비교가 자리를 맡아 뒀다. */
    private void leaveAndBeHeldByAnotherServer(Participant participant) {
        reconciler.reconcile();
        assertConfirmed(participant);
        leaveLiveKit(participant);
        reconciler.reconcile();
        assertHeld(participant, session);
    }

    /** 참가자 목록을 받은 직후 {@code change}가 일어난 비교를 실행하고, 그 직후의 자리를 돌려준다. */
    private List<Map<String, Object>> reconcileWithTheListFromBefore(Runnable change) {
        var changing = new AtomicBoolean();
        var changed = new AtomicReference<List<Map<String, Object>>>();
        when(rooms.listParticipants(session)).thenAnswer(call -> {
            var listed = participants(session);
            if (!changing.getAndSet(true)) {
                change.run();
                changed.set(seats(session));
            }
            return listed;
        });
        reconciler.reconcile();
        assertThat(changed.get()).as("조회하는 사이 자리가 바뀌었다").isNotNull();
        return changed.get();
    }

    /** 방 목록에 아직 없던 방이다. 방 목록만 보고 참가자가 없다고 보면 막 접속한 회원의 자리를 놓는다. */
    @Test
    void firstMemberWhoJoinsWhileTheRoomsAreListedKeepsTheSeat() {
        var first = new AtomicReference<Participant>();
        when(rooms.listSessionIds()).thenAnswer(call -> {
            first.set(connect(member));
            return List.of();
        });

        reconciler.reconcile();

        assertConfirmed(first.get());
    }

    /** 방 목록에 없다고 참가자가 없는 것은 아니다. 참가자를 조회해야 다시 접속한 회원을 찾는다. */
    @Test
    void memberWhoReconnectedToARoomMissingFromTheListIsConfirmedAtTheNewTime() throws Exception {
        var older = connect(member);
        var newer = reconnected(older);
        leaveLiveKit(older);
        enterLiveKit(newer);
        when(rooms.listSessionIds()).thenReturn(List.of());

        reconciler.reconcile();

        assertConfirmed(newer);
        assertThat(participants(session)).containsExactly(newer);
    }

    @Test
    void sameConnectionFoundAgainAfterAWronglyEmptyListIsConfirmedAgain() throws Exception {
        var connection = connect(member);
        when(rooms.listParticipants(session)).thenReturn(List.of());
        reconciler.reconcile();
        assertHeld(connection, session);

        when(rooms.listParticipants(session)).thenAnswer(call -> participants(session));
        reconciler.reconcile();

        assertConfirmed(connection);
        assertThat(participants(session)).containsExactly(connection);
    }

    /** 두 접속은 예약이 같고 접속 시각만 다르다. 가장 구분하기 어려운 1ms 차이로 확인한다. */
    @ParameterizedTest
    @CsvSource({"participant_left,PARTICIPANT_REMOVED", "participant_left,CONNECTION_TIMEOUT", "participant_joined,"})
    void lateEventOfAnOlderConnectionDoesNotChangeTheSeatHeldForTheNewerOne(String event, String reason) throws Exception {
        var older = connect(member);
        var newer = reconnectedAfterOneMillisecond(older);
        leaveLiveKit(older);
        enterLiveKit(newer);
        joined(newer);
        when(rooms.listParticipants(session)).thenReturn(List.of());
        reconciler.reconcile();
        assertHeld(newer, session);
        var held = seats(session);

        send(event, older, session, reason);
        assertThat(seats(session)).isEqualTo(held);

        when(rooms.listParticipants(session)).thenAnswer(call -> participants(session));
        reconciler.reconcile();
        assertConfirmed(newer);
        assertThat(participants(session)).containsExactly(newer);
    }

    /**
     * LiveKit은 종료 알림을 보낸 직후에도 나간 참가자를 잠깐 목록에 남긴다. 이미 나간 접속을 내보내면, 같은 예약으로
     * 막 다시 접속한 새 연결이 대신 끊길 수 있다.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void connectionEndedByAnEventIsNeitherRevivedNorRemovedWhileItLingersInTheList(boolean expired) throws Exception {
        var ended = connectAMinuteAgo(member);
        joined(ended);
        left(ended, "CONNECTION_TIMEOUT");
        if (expired) {
            fixture.expireAt(session, member, ended.joinedAtMs() + 30_000);
        }
        var held = seats(session);

        for (var listed : List.of(List.of(ended), List.<Participant>of(), List.of(ended))) {
            when(rooms.listParticipants(session)).thenReturn(listed);
            reconciler.reconcile();
            assertThat(seats(session)).as("참가자 목록: %s", listed).isEqualTo(held);
        }
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    /** 자리를 비교 전에 읽은 상태로 판단하면 끝난 접속인지 알 수 없다. */
    @Test
    void connectionsWhoseEndIsProcessedDuringTheLookupAreNotRemoved() throws Exception {
        var joinMissed = connectWithoutEvent(member);
        var older = connect(leader);
        var reconnectionMissed = reconnected(older);
        leaveLiveKit(older);
        enterLiveKit(reconnectionMissed);
        var ended = new AtomicReference<List<Map<String, Object>>>();
        when(rooms.listParticipants(session)).thenAnswer(call -> {
            left(joinMissed, "CLIENT_INITIATED");
            left(reconnectionMissed, "CLIENT_INITIATED");
            ended.set(seats(session));
            return List.of(joinMissed, reconnectionMissed);
        });

        var logs = logsWhileReconciling(Level.INFO);

        verify(rooms, never()).disconnect(anyLong(), any(), any());
        assertThat(ended.get()).isNotNull();
        assertThat(seats(session)).isEqualTo(ended.get());
        assertThat(logs).as("하지 않은 일은 남기지 않는다")
                .noneMatch(mentions(session, member)).noneMatch(mentions(session, leader));
    }

    @Test
    void reconnectionAfterTheHeldSeatExpiredIsRemovedUnlikeTheEndedConnection() throws Exception {
        var ended = connect(member);
        leaveLiveKit(ended);
        left(ended, "CONNECTION_TIMEOUT");
        fixture.expireAfterSeconds(session, member, -60);
        var expired = seats(session);
        enterLiveKit(reconnected(ended));

        reconciler.reconcile();

        assertThat(participants(session)).isEmpty();
        assertThat(seats(session)).isEqualTo(expired);
    }

    /** 자리에 같은 접속이 기록돼 있어도 끝난 접속이 아니다. */
    @Test
    void memberBannedRightAfterTheSeatWasConfirmedIsRemoved() {
        var banned = connectWithoutEvent(member);
        when(rooms.listParticipants(session)).thenAnswer(call -> {
            var listed = participants(session);
            joined(banned);
            db.update("insert into session_entry_bans(session_id, user_id) values (?,?)", session, member);
            return listed;
        });

        reconciler.reconcile();

        assertThat(participants(session)).isEmpty();
    }

    @Test
    void lateJoinEventKeepsTheSeatThatWasAlreadyConfirmed() throws Exception {
        var missed = connectWithoutEvent(member);
        reconciler.reconcile();

        joined(missed);

        assertConfirmed(missed);
        assertThat(participants(session)).containsExactly(missed);
    }

    /** 늦게 온 알림은 지금 접속해 있다는 증거가 아니다. 실제로 접속해 있으면 다음 비교가 찾는다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lateJoinEventOfTheMissingConnectionChangesNothingUntilItIsFoundAgain(boolean expired) throws Exception {
        var missing = connectAMinuteAgo(member);
        joined(missing);
        leaveLiveKit(missing);
        reconciler.reconcile();
        assertHeld(missing, session);
        if (expired) {
            fixture.expireAt(session, member, missing.joinedAtMs() + 30_000);
        }
        var held = seats(session);

        for (int i = 0; i < 2; i++) {
            joined(missing);
            assertThat(seats(session)).isEqualTo(held);
        }

        enterLiveKit(missing);
        reconciler.reconcile();
        assertConfirmed(missing);
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    /** 알림이 잠금을 기다리는 사이 비교가 자리를 맡아 둔다. 기다리기 전의 상태로 판단하면 자리를 되살린다. */
    @Test
    void joinEventThatWaitedWhileTheSeatWasHeldDoesNotReviveIt() throws Exception {
        var missing = connect(member);
        leaveLiveKit(missing);

        try (var worker = Executors.newSingleThreadExecutor()) {
            var handling = transactions.execute(status -> {
                db.queryForObject("select id from study_sessions where id=? for update", Long.class, session);
                var pending = worker.submit(() -> {
                    joined(missing);
                    return null;
                });
                awaitLockWait(pending);
                // 이 트랜잭션에서 실행되므로 알림보다 먼저 자리를 바꾸고 함께 커밋한다.
                reconciler.reconcile();
                return pending;
            });
            assertThat(handling).succeedsWithin(Duration.ofSeconds(10));
        }

        assertHeld(missing, session);
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    @Test
    void connectionMadeOneMillisecondAfterTheMissingOneIsConfirmedByItsEvent() throws Exception {
        var missing = connect(member);
        leaveLiveKit(missing);
        reconciler.reconcile();
        var returned = reconnectedAfterOneMillisecond(missing);
        enterLiveKit(returned);

        joined(returned);

        assertConfirmed(returned);
    }

    /** 저장된 시각만으로는 비교가 맡아 둔 접속과 구분되지 않는다. 끊지 않고 다음 비교에 맡긴다. */
    @Test
    void connectionMadeOneMillisecondAfterTheEndedOneIsKeptAndConfirmedByTheNextRun() throws Exception {
        var ended = connect(member);
        leaveLiveKit(ended);
        left(ended, "CONNECTION_TIMEOUT");
        var held = seats(session);
        var returned = reconnectedAfterOneMillisecond(ended);
        enterLiveKit(returned);

        joined(returned);
        assertThat(seats(session)).isEqualTo(held);

        reconciler.reconcile();
        assertConfirmed(returned);
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    @Test
    void reconnectionToAHeldSeatWhoseEventWasMissedIsConfirmed() throws Exception {
        var ended = connect(member);
        leaveLiveKit(ended);
        left(ended, "CONNECTION_TIMEOUT");
        var returned = reconnected(ended);
        enterLiveKit(returned);

        reconciler.reconcile();

        assertConfirmed(returned);
        assertThat(participants(session)).containsExactly(returned);
    }

    @Test
    void lateJoinEventOfAMemberBannedWhileTheSeatWasHeldIsIgnoredAndTheNextRunRemovesTheConnection() throws Exception {
        var missing = connect(member);
        leaveLiveKit(missing);
        reconciler.reconcile();
        db.update("insert into session_entry_bans(session_id, user_id) values (?,?)", session, member);
        enterLiveKit(missing);
        var held = seats(session);

        joined(missing);
        assertThat(seats(session)).isEqualTo(held);
        assertThat(participants(session)).containsExactly(missing);

        reconciler.reconcile();
        assertThat(participants(session)).isEmpty();
    }

    /** 이미 새 접속으로 바뀐 옛 접속이다. 내보내면 같은 예약으로 막 다시 접속한 새 연결이 대신 끊길 수 있다. */
    @ParameterizedTest(name = "알림: {0}, 만료: {1}")
    @CsvSource({"true,false", "true,true", "false,false", "false,true"})
    void connectionOlderThanTheOneRecordedInTheHeldSeatIsIgnored(boolean lateEvent, boolean expired) throws Exception {
        var older = connectAMinuteAgo(member);
        joined(older);
        var newer = reconnected(older);
        joined(newer);
        left(newer, "CONNECTION_TIMEOUT");
        if (expired) {
            fixture.expireAt(session, member, older.joinedAtMs() + 30_000);
        }
        var held = seats(session);

        process(lateEvent, older);

        assertThat(seats(session)).isEqualTo(held);
        verify(rooms, never()).disconnect(anyLong(), any(), any());
    }

    /** 접속 시각은 같은 예약 안에서만 비교한다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void oldDeviceIsRemovedWhileTheSeatOfTheNewDeviceIsHeld(boolean lateEvent) throws Exception {
        var old = connectAMinuteAgo(member);
        joined(old);
        var current = switchDevice(old);
        joined(current);
        left(current, "CONNECTION_TIMEOUT");
        var held = seats(session);

        process(lateEvent, old);

        assertThat(participants(session)).isEmpty();
        assertThat(seats(session)).isEqualTo(held);
    }

    @Test
    void lateRemovalEventFreesTheHeldSeat() throws Exception {
        var gone = connect(member);
        leaveLiveKit(gone);
        reconciler.reconcile();

        left(gone, "PARTICIPANT_REMOVED");

        assertThat(seats(session)).extracting("user_id").doesNotContain(member);
    }

    @Test
    void lateDisconnectionEventNeitherExtendsTheHeldSeatNorLetsTheEndedConnectionBack() throws Exception {
        var gone = connect(member);
        leaveLiveKit(gone);
        reconciler.reconcile();
        var expiresAt = seatOf(gone).get("expires_at");

        left(gone, "CONNECTION_TIMEOUT");
        enterLiveKit(gone);
        reconciler.reconcile();

        assertThat(expiresAt).isNotNull();
        assertThat(seatOf(gone)).containsEntry("expires_at", expiresAt);
    }

    @Test
    void onlyRoomsOfEndedSessionsAreDeleted() throws Exception {
        long ended = startOtherSession();
        var oldToken = connect(member, ended);
        sessions.end(leader, studyOf(ended), ended);
        // 서버가 방을 지운 뒤 만료 전 토큰으로 다시 들어오면 방이 다시 생긴다.
        liveKit.put(ended, new CopyOnWriteArrayList<>(List.of(reconnected(oldToken))));
        long unknown = Long.MAX_VALUE;
        var elsewhere = connection(member, UUID.randomUUID());
        liveKit.put(unknown, new CopyOnWriteArrayList<>(List.of(elsewhere)));
        liveKit.put(session, new CopyOnWriteArrayList<>());

        reconciler.reconcile();

        assertThat(liveKit).containsOnlyKeys(session, unknown);
        assertThat(participants(unknown)).containsExactly(elsewhere);
    }

    @Test
    void failureToListTheRoomsIsNotAnEmptyListAndIsLoggedOnce() throws Exception {
        leaveLiveKit(connect(member));
        var seats = seats(session);
        when(rooms.listSessionIds()).thenThrow(
                new UncheckedIOException("LiveKit 요청 실패", new ConnectException("Connection refused")));

        var warnings = logsWhileReconciling(Level.WARN);

        assertThat(seats(session)).isEqualTo(seats);
        assertThat(warnings).singleElement().asString().contains("ConnectException", "Connection refused");
    }

    /** 처리 순서를 정하지 않으므로, 세 회차 가운데 실제로 두 번째로 조회한 회차가 실패하게 한다. */
    @Test
    void failureToListTheParticipantsOfOneSessionChangesNothingThereAndDoesNotStopTheOthers() throws Exception {
        var targets = List.of(session, startOtherSession(), startOtherSession());
        var missed = new HashMap<Long, Participant>();
        for (long target : targets) {
            connect(leader, target);
            missed.put(target, connectWithoutEvent(member, target));
        }
        var before = new HashMap<Long, List<Map<String, Object>>>();
        targets.forEach(target -> before.put(target, seats(target)));
        var requested = new ArrayList<Long>();
        when(rooms.listParticipants(anyLong())).thenAnswer(call -> {
            failOnTheSecond(call.getArgument(0), targets, requested);
            return participants(call.getArgument(0));
        });

        var warnings = logsWhileReconciling(Level.WARN);

        assertThat(requested).containsExactlyInAnyOrderElementsOf(targets);
        long failed = requested.get(1);
        assertThat(seats(failed)).isEqualTo(before.get(failed));
        assertConfirmed(missed.get(requested.getFirst()), requested.getFirst());
        assertConfirmed(missed.get(requested.getLast()), requested.getLast());
        assertThat(warnings).filteredOn(mentions(failed)).singleElement().asString()
                .contains("ConnectException", "Connection refused");
    }

    @Test
    void failureToDeleteOneRoomDoesNotStopTheOthers() throws Exception {
        var targets = List.of(session, startOtherSession(), startOtherSession());
        for (long target : targets) {
            connect(member, target);
            sessions.end(leader, studyOf(target), target);
        }
        var requested = new ArrayList<Long>();
        doAnswer(call -> {
            failOnTheSecond(call.getArgument(0), targets, requested);
            return liveKit.remove(call.<Long>getArgument(0));
        }).when(rooms).deleteRoom(anyLong());

        var warnings = logsWhileReconciling(Level.WARN);

        assertThat(requested).containsExactlyInAnyOrderElementsOf(targets);
        assertThat(liveKit).containsOnlyKeys(requested.get(1));
        assertThat(warnings).filteredOn(mentions(requested.get(1))).singleElement().asString()
                .contains("ConnectException", "Connection refused");
    }

    /** 다른 테스트가 남긴 회차의 요청은 세지 않는다. */
    private static void failOnTheSecond(long sessionId, List<Long> targets, List<Long> requested) {
        if (targets.contains(sessionId)) {
            requested.add(sessionId);
            if (requested.size() == 2) {
                throw new UncheckedIOException("LiveKit 요청 실패", new ConnectException("Connection refused"));
            }
        }
    }

    @Test
    void failureToRemoveOneParticipantDoesNotStopTheOthers() throws Exception {
        leaveLiveKit(connect(leader));
        var before = connectWithoutEvent(fixture.addMember(study));
        var failing = connectWithoutSeat(member);
        connectWithoutSeat(fixture.addMember(study));
        var after = connectWithoutEvent(fixture.addMember(study));
        doThrow(new UncheckedIOException("LiveKit 요청 실패", new ConnectException("Connection refused")))
                .when(rooms).disconnect(eq(session), eq(failing.connection()), any());

        var warnings = logsWhileReconciling(Level.WARN);

        assertConfirmed(before);
        assertConfirmed(after);
        assertThat(participants(session)).containsExactlyInAnyOrder(before, failing, after);
        assertThat(seats(session)).filteredOn("user_id", leader).extracting("expires_at").doesNotContainNull();
        assertThat(warnings).filteredOn(mentions(session, member)).singleElement().asString()
                .contains("ConnectException", "Connection refused");
    }

    /** DB 오류를 자격 없음으로 보면 정당하게 접속한 회원을 내보낸다. */
    @Test
    void databaseFailureWhileConfirmingNeitherRemovesTheMemberNorStopsTheOthers() throws Exception {
        var before = connectWithoutEvent(leader);
        var failing = connectWithoutEvent(member);
        var after = connectWithoutEvent(fixture.addMember(study));
        var pending = seatOf(failing);
        List<String> warnings;

        try (var worker = Executors.newSingleThreadExecutor()) {
            warnings = transactions.execute(status -> {
                db.queryForObject("select id from users where id=? for update", Long.class, member);
                var reconciling = worker.submit(() -> logsWhileReconciling(Level.WARN));
                // 이 회원의 확정이 잠금을 기다리기 시작하면 그 조회만 취소해 DB 오류를 낸다.
                var waiting = awaitLockWait(reconciling);
                db.execute("kill query " + waiting.getFirst());
                assertThat(reconciling).succeedsWithin(Duration.ofSeconds(10));
                return reconciling.resultNow();
            });
        }

        assertThat(participants(session)).containsExactlyInAnyOrder(before, failing, after);
        assertThat(seatOf(failing)).isEqualTo(pending);
        assertConfirmed(before);
        assertConfirmed(after);
        assertThat(warnings).anyMatch(mentions(session, member));
    }

    /** 자리를 먼저 잠그면 입장이나 회차 종료와 교착될 수 있다. 기다리는 동안 바뀐 자리는 덮어쓰지 않는다. */
    @Test
    void holdingWaitsForTheSessionBeforeTheSeatAndKeepsTheConnectionConfirmedMeanwhile() throws Exception {
        var older = connect(member);
        leaveLiveKit(older);
        var newer = reconnected(older);

        try (var worker = Executors.newSingleThreadExecutor()) {
            var reconciling = transactions.execute(status -> {
                db.queryForObject("select id from study_sessions where id=? for update", Long.class, session);
                var pending = worker.submit(reconciler::reconcile);
                awaitLockWait(pending);
                assertThatCode(() -> db.queryForList(
                        "select seat_no from session_entry_seats where session_id=? for update nowait", session))
                        .doesNotThrowAnyException();
                assertThat(liveEntry.confirmReservation(member, study, session,
                        newer.connection().reservationId(), newer.joinedAtMs())).isTrue();
                return pending;
            });
            assertThat(reconciling).succeedsWithin(Duration.ofSeconds(10));
        }

        assertConfirmed(newer);
    }

    @Test
    void sessionThatAlreadyMatchesIsNotWaitedForWhileAnotherTransactionLocksIt() throws Exception {
        connect(leader);
        connect(member);
        var seats = seats(session);

        try (var worker = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                db.queryForList("select id from users where id in (?,?) for update", leader, member);
                db.queryForList("select id from studies where id=? for update", study);
                db.queryForList("select user_id from study_members where study_id=? for update", study);
                db.queryForList("select id from study_sessions where id=? for update", session);
                db.queryForList("select seat_no from session_entry_seats where session_id=? for update", session);
                assertThat(worker.submit(reconciler::reconcile)).succeedsWithin(Duration.ofSeconds(10));
            });
        }

        verify(rooms, atLeastOnce()).listParticipants(session);
        assertThat(seats(session)).isEqualTo(seats);
    }

    /** LiveKit이 멈춰도 다른 요청이 쓸 DB 연결이 줄어들지 않는다. */
    @Test
    void liveKitIsCalledWithoutHoldingADatabaseConnectionOrTransaction() throws Exception {
        connectWithoutEvent(leader);
        connectWithoutSeat(member);
        long ended = startOtherSession();
        connect(member, ended);
        sessions.end(leader, studyOf(ended), ended);
        holdingDatabase.clear();

        reconciler.reconcile();

        assertThat(holdingDatabase).isEqualTo(Map.of(
                "listSessionIds", false, "listParticipants", false, "disconnect", false, "deleteRoom", false));
    }

    @Test
    void withoutLiveKitSettingsNeitherLiveKitNorTheDatabaseIsUsed() throws Exception {
        leaveLiveKit(connect(member));
        var seats = seats(session);
        when(rooms.isConfigured()).thenReturn(false);

        // 같은 연결로 실행해, 이 연결이 보낸 조회 수로 확인한다.
        var selects = transactions.execute(status -> {
            long before = sentSelects();
            reconciler.reconcile();
            return sentSelects() - before;
        });

        assertThat(selects).isZero();
        assertThat(seats(session)).isEqualTo(seats);
        verify(rooms, never()).listSessionIds();
        verify(rooms, never()).listParticipants(anyLong());
    }

    @Test
    void changesAreLoggedWithTheSessionAndTheMemberButWithoutReservationsAndSecrets() throws Exception {
        var held = connect(leader);
        leaveLiveKit(held);
        var confirmed = connectWithoutEvent(member);
        var removed = connectWithoutSeat(fixture.addMember(study));
        long ended = startOtherSession();
        connect(member, ended);
        sessions.end(leader, studyOf(ended), ended);

        var logs = logsWhileReconciling(Level.INFO);

        assertThat(logs).anyMatch(mentions(session, held.connection().userId()))
                .anyMatch(mentions(session, confirmed.connection().userId()))
                .anyMatch(mentions(session, removed.connection().userId()))
                .anyMatch(mentions(ended));
        assertThat(String.join("\n", logs)).doesNotContain(LiveWebhookApiIntegrationTest.SECRET,
                held.connection().reservationId().toString(), confirmed.connection().reservationId().toString(),
                removed.connection().reservationId().toString());
    }

    @Test
    void reconcilingIsScheduledWithAThirtySecondDelay(@Autowired List<ScheduledTaskHolder> holders) {
        assertThat(holders).flatExtracting(ScheduledTaskHolder::getScheduledTasks)
                .filteredOn(task -> task.toString().endsWith("LiveReconcileService.reconcile"))
                .singleElement().satisfies(task -> assertThat(task.getTask()).isInstanceOfSatisfying(FixedDelayTask.class,
                        delay -> assertThat(delay.getIntervalDuration()).isEqualTo(Duration.ofSeconds(30))));
    }

    private static Participant connection(long userId, UUID reservationId) {
        return new Participant(new Connection(userId, reservationId), "PA_" + UUID.randomUUID(), LiveFixture.nextJoinedAtMs(), true);
    }

    /** 같은 예약으로 다시 접속하면 sid가 달라지고 접속 시각이 커진다. */
    private static Participant reconnected(Participant participant) {
        return connection(participant.connection().userId(), participant.connection().reservationId());
    }

    private static Participant reconnectedAfterOneMillisecond(Participant participant) {
        return new Participant(participant.connection(), "PA_" + UUID.randomUUID(), participant.joinedAtMs() + 1, true);
    }

    /** 목록에는 나오지만 아직 ACTIVE가 아니다. */
    private static Participant joining(Participant participant) {
        return new Participant(participant.connection(), participant.sid(), participant.joinedAtMs(), false);
    }

    private long startOtherSession() {
        long other = fixture.createStudy();
        fixture.addToStudy(other, member);
        return fixture.startSession(other);
    }

    private long studyOf(long sessionId) {
        return db.queryForObject("select study_id from study_sessions where id=?", Long.class, sessionId);
    }

    /** 자리를 예약하고, 그 예약으로 맺을 접속을 돌려준다. */
    private Participant reserve(long userId, long sessionId) {
        return connection(userId, fixture.reserve(userId, studyOf(sessionId), sessionId));
    }

    private Participant reserve(long userId) {
        return reserve(userId, session);
    }

    private Participant switchDevice(Participant current) {
        long userId = current.connection().userId();
        var decision = liveEntry.join(userId, study, session, false, UUID.randomUUID(), current.connection().reservationId());
        return connection(userId, ((SessionSeatDecision.Reserved) decision).reservationId());
    }

    private Participant connect(long userId, long sessionId) throws Exception {
        var participant = connectWithoutEvent(userId, sessionId);
        send("participant_joined", participant, sessionId, null);
        assertConfirmed(participant, sessionId);
        return participant;
    }

    private Participant connect(long userId) throws Exception {
        return connect(userId, session);
    }

    private Participant connectWithoutEvent(long userId, long sessionId) {
        var participant = reserve(userId, sessionId);
        enterLiveKit(participant, sessionId);
        return participant;
    }

    private Participant connectWithoutEvent(long userId) {
        return connectWithoutEvent(userId, session);
    }

    /** 참가 알림 없이 1분 전에 접속했다. 만료 시각을 접속 시각 앞뒤로 옮겨도 이미 지난 시각이 되게 한다. */
    private Participant connectAMinuteAgo(long userId) {
        var now = reserve(userId);
        var participant = new Participant(now.connection(), now.sid(), now.joinedAtMs() - 60_000, true);
        enterLiveKit(participant);
        return participant;
    }

    private void process(boolean lateEvent, Participant... participants) throws Exception {
        if (!lateEvent) {
            reconciler.reconcile();
            return;
        }
        for (var participant : participants) {
            joined(participant);
        }
    }

    /** 지금은 없는 예약의 토큰으로 접속했다. */
    private Participant connectWithoutSeat(long userId) {
        var participant = connection(userId, UUID.randomUUID());
        enterLiveKit(participant);
        return participant;
    }

    private void fillOtherSeats() throws Exception {
        for (int i = 0; i < 5; i++) {
            connect(fixture.addMember(study));
        }
    }

    private void enterLiveKit(Participant participant, long sessionId) {
        liveKit.computeIfAbsent(sessionId, id -> new CopyOnWriteArrayList<>()).add(participant);
    }

    private void enterLiveKit(Participant participant) {
        enterLiveKit(participant, session);
    }

    private void leaveLiveKit(Participant participant) {
        liveKit.getOrDefault(session, new CopyOnWriteArrayList<>()).remove(participant);
    }

    private List<Participant> participants(long sessionId) {
        return List.copyOf(liveKit.getOrDefault(sessionId, List.of()));
    }

    private void joined(Participant participant) throws Exception {
        send("participant_joined", participant, session, null);
    }

    private void left(Participant participant, String reason) throws Exception {
        send("participant_left", participant, session, reason);
    }

    private void send(String event, Participant participant, long sessionId, String reason) throws Exception {
        var connection = participant.connection();
        var body = LiveWebhook.participantEvent(event, "session-" + sessionId,
                "member-" + connection.userId() + "-" + connection.reservationId(),
                participant.sid(), participant.joinedAtMs(), reason);
        events.handle(LiveWebhook.sign(body, LiveWebhookApiIntegrationTest.KEY, LiveWebhookApiIntegrationTest.SECRET,
                Instant.now().plusSeconds(300)), body);
    }

    /** 이 트랜잭션의 잠금을 기다리기 시작하면, 기다리는 DB 연결의 ID를 돌려준다. */
    private List<Long> awaitLockWait(Future<?> waiting) {
        return await().pollInSameThread().pollInterval(Duration.ofMillis(20)).atMost(Duration.ofSeconds(10))
                .failFast("잠금을 기다리지 않고 끝났다", waiting::isDone)
                .until(() -> db.queryForList("""
                        select t.processlist_id from performance_schema.data_lock_waits w
                        join performance_schema.threads t on t.thread_id=w.requesting_thread_id
                        where w.blocking_thread_id=ps_current_thread_id()
                        """, Long.class), found -> !found.isEmpty());
    }

    private void requested(String request) throws SQLException {
        var pool = db.getDataSource().unwrap(HikariDataSource.class).getHikariPoolMXBean();
        boolean holding = TransactionSynchronizationManager.isActualTransactionActive() || pool.getActiveConnections() > 0;
        holdingDatabase.merge(request, holding, Boolean::logicalOr);
    }

    /** 이 회차의 자리에 남은 시간을 2분 넘게 줄인다. 확정된 자리에는 만료 시각이 없어 그대로다. */
    private void passTwoMinutes() {
        db.update("update session_entry_seats set expires_at=expires_at - interval 121 second where session_id=?", session);
    }

    private LocalDateTime utcNow() {
        return db.queryForObject("select utc_timestamp(6)", LocalDateTime.class);
    }

    private long sentSelects() {
        return db.queryForObject("show session status like 'Com_select'", (row, index) -> row.getLong("Value"));
    }

    private List<Map<String, Object>> seats(long sessionId) {
        return db.queryForList("select * from session_entry_seats where session_id=? order by seat_no", sessionId);
    }

    /** 이 접속의 예약이 차지한 자리. */
    private Map<String, Object> seatOf(Participant participant, long sessionId) {
        return db.queryForMap("select * from session_entry_seats where session_id=? and user_id=? and reservation_id=?",
                sessionId, participant.connection().userId(), participant.connection().reservationId().toString());
    }

    private Map<String, Object> seatOf(Participant participant) {
        return seatOf(participant, session);
    }

    private void assertConfirmed(Participant participant, long sessionId) {
        assertThat(seatOf(participant, sessionId)).containsEntry("expires_at", null)
                .containsEntry("connection_joined_at_ms", participant.joinedAtMs());
    }

    private void assertConfirmed(Participant participant) {
        assertConfirmed(participant, session);
    }

    private void assertHeld(Participant participant, long sessionId) {
        assertThat(seatOf(participant, sessionId).get("expires_at")).isNotNull();
    }

    private void assertRoomFull(long userId) {
        assertThatThrownBy(() -> reserve(userId)).hasMessage(SessionErrorCode.ROOM_FULL.getDefaultMessage());
    }

    /** 이 수준으로 남긴 로그. 원인까지 포함한다. */
    private List<String> logsWhileReconciling(Level level) {
        var logger = (Logger) LoggerFactory.getLogger("com.covia.api.studysession");
        var original = logger.getLevel();
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.setLevel(Level.INFO);
        logger.addAppender(logs);
        try {
            reconciler.reconcile();
        } finally {
            logger.detachAppender(logs);
            logger.setLevel(original);
        }
        return logs.list.stream().filter(event -> event.getLevel() == level)
                .map(event -> event.getFormattedMessage() + "\n" + ThrowableProxyUtil.asString(event.getThrowableProxy()))
                .toList();
    }

    /** 원인을 뺀 첫 줄에서 찾는다. ID가 다른 숫자의 일부로 나온 것은 세지 않는다. */
    private static Predicate<String> mentions(long... ids) {
        return log -> {
            var message = log.lines().findFirst().orElseThrow();
            for (long id : ids) {
                if (!Pattern.compile("(?<!\\d)" + id + "(?!\\d)").matcher(message).find()) {
                    return false;
                }
            }
            return true;
        };
    }
}
