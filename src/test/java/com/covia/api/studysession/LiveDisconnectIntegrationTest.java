package com.covia.api.studysession;

import com.covia.api.auth.dto.WithdrawalIn;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.service.WithdrawalService;
import com.covia.api.global.error.CommonErrorCode;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.study.api.StudyLiveAccess;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.service.LiveDisconnectService;
import com.covia.api.studysession.service.LiveRoomClient;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 예약 실행은 멈추고 작업을 직접 처리한다. 백그라운드 실행이 먼저 처리해 결과가 달라지지 않게 한다. */
@SpringBootTest(properties = {"app.study-session.start-enabled=true", "app.study.lifecycle-enabled=true"})
@MockitoBean(types = TaskScheduler.class)
class LiveDisconnectIntegrationTest {
    private static final String PASSWORD = "fixture";
    private static final long JOINED_AT_MS = 1_797_987_854_195L;
    /** 작업 목록에서 회원이 없는 방 삭제 작업. */
    private static final String ROOM = "room";

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transactions;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired StudyLiveAccess liveAccess;
    @Autowired LiveDisconnectService disconnects;
    @Autowired LiveDisconnectTasks tasks;
    @Autowired WithdrawalService withdrawal;
    @Autowired UserRegistration registration;
    @Autowired WebApplicationContext web;
    @MockitoBean LiveRoomClient rooms;
    private MockMvc mvc;
    private long leader;
    private long member;
    private long study;
    private long session;
    private final List<Long> accounts = new ArrayList<>();

    @BeforeEach
    void fixture() {
        mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        leader = register();
        study = createStudy();
        member = register();
        addToStudy(study, member);
        session = startSession(study);
        when(rooms.isConfigured()).thenReturn(true);
    }

    @AfterEach
    void clean() {
        db.update("delete from studies where created_by_user_id=?", leader);
        for (long id : accounts) {
            db.update("delete from withdrawal_session_cleanup where user_id=?", id);
            db.update("delete from auth_identities where user_id=?", id);
            db.update("delete from users where id=?", id);
        }
    }

    @Test
    void leavingTheStudyFreesOnlyTheMembersSeatInItsLiveSession() {
        connect(member, study, session);
        var leaderSeat = connect(leader, study, session);
        long otherStudy = createStudy();
        addToStudy(otherStudy, member);
        long otherSession = startSession(otherStudy);
        var otherSeat = connect(member, otherStudy, otherSession);
        clearTasks(session);
        clearTasks(otherSession);

        studies.leave(member, study);

        assertThat(seatsOf(session)).isEqualTo(Map.of(leader, leaderSeat));
        assertThat(tasksOf(session)).containsExactly(member);
        assertThat(seatsOf(otherSession)).isEqualTo(Map.of(member, otherSeat));
        assertThat(tasksOf(otherSession)).isEmpty();
    }

    @Test
    void leavingRequestsDisconnectOnlyWhileASessionIsLiveEvenWithoutASeat() {
        long another = register();
        addToStudy(study, another);
        studies.leave(another, study);
        assertThat(tasksOf(session)).as("알림을 잃어 자리 없이 접속해 있을 수 있다").containsExactly(another);

        sessions.end(leader, study, session);
        long preparing = createSession(study);
        studies.leave(member, study);
        assertThat(tasksOf(session)).containsExactly(another);
        assertThat(tasksOf(preparing)).isEmpty();
    }

    @Test
    void withdrawingRequestsDisconnectInEveryLiveSessionOfTheStudiesStillJoinedEvenWithoutASeat() {
        long otherStudy = createStudy();
        addToStudy(otherStudy, member);
        long otherSession = startSession(otherStudy);
        long endedStudy = createStudy();
        addToStudy(endedStudy, member);
        long ended = startSession(endedStudy);
        sessions.end(leader, endedStudy, ended);
        long preparing = createSession(endedStudy);
        long leftStudy = createStudy();
        addToStudy(leftStudy, member);
        studies.leave(member, leftStudy);
        long startedAfterLeaving = startSession(leftStudy);

        withdrawal.withdraw(member, new WithdrawalIn(PASSWORD));

        assertThat(tasksOf(session)).containsExactly(member);
        assertThat(tasksOf(otherSession)).containsExactly(member);
        assertThat(tasksOf(ended)).as("끝난 회차").isEmpty();
        assertThat(tasksOf(preparing)).as("시작하지 않은 회차").isEmpty();
        assertThat(tasksOf(startedAfterLeaving)).as("이미 나간 스터디").isEmpty();
    }

    /** 화상을 쓰지 않는 환경에서 처리되지 않을 작업이 쌓이지 않게 한다. */
    @Test
    void withoutLiveKitSettingsLeavingRequestsDisconnectOnlyIfASeatWasFreed() {
        when(rooms.isConfigured()).thenReturn(false);
        long withoutSeat = register();
        addToStudy(study, withoutSeat);
        connect(member, study, session);
        clearTasks(session);

        studies.leave(withoutSeat, study);
        studies.leave(member, study);

        assertThat(seatsOf(session)).isEmpty();
        assertThat(tasksOf(session)).containsExactly(member);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void leavingTheLiveRoomFreesTheSeatWhetherOrNotTheConnectionWasConfirmed(boolean confirmed) throws Exception {
        var reservation = confirmed ? connect(member, study, session) : reserve(member, study, session);
        var leaderSeat = connect(leader, study, session);
        clearTasks(session);

        accepts(leaveLive(member, study, session, reservation));

        assertThat(seatsOf(session)).isEqualTo(Map.of(leader, leaderSeat));
        assertThat(tasksOf(session)).containsExactly(member);
    }

    @Test
    void leavingTheLiveRoomTwiceRequestsOneDisconnect() throws Exception {
        var reservation = connect(member, study, session);
        clearTasks(session);

        accepts(leaveLive(member, study, session, reservation));
        accepts(leaveLive(member, study, session, reservation));

        assertThat(tasksOf(session)).containsExactly(member);
    }

    @Test
    void leavingWithAReservationThatIsNotTheCallersCurrentOneChangesNothing() throws Exception {
        var old = connect(member, study, session);
        var current = switchDevice(member, study, session, old);
        var leaderSeat = connect(leader, study, session);
        clearTasks(session);

        accepts(leaveLive(member, study, session, old));
        accepts(leaveLive(member, study, session, leaderSeat));

        assertThat(seatsOf(session)).isEqualTo(Map.of(member, current, leader, leaderSeat));
        assertThat(tasksOf(session)).isEmpty();
    }

    @Test
    void leavingAfterTheSessionEndedChangesNothing() throws Exception {
        var reservation = connect(member, study, session);
        clearTasks(session);
        sessions.end(leader, study, session);

        accepts(leaveLive(member, study, session, reservation));

        assertThat(tasksOf(session)).containsExactly(ROOM);
    }

    @Test
    void leavingAfterTheStudyClosedIsRejectedAndKeepsTheRoomDeletion() throws Exception {
        var reservation = connect(member, study, session);
        clearTasks(session);
        sessions.end(leader, study, session);
        studies.close(leader, study, 0);

        rejects(leaveLive(member, study, session, reservation), StudyErrorCode.STUDY_CLOSED);

        assertThat(tasksOf(session)).containsExactly(ROOM);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"reservationId\":null}", "{\"reservationId\":\"R5\"}"})
    void leavingWithoutAValidReservationIdIsRejected(String body) throws Exception {
        rejects(send(study, session, body, login(member), csrf()), CommonErrorCode.INVALID_INPUT);
    }

    @Test
    void leavingAnInaccessibleStudyOrSessionIsNotFound() throws Exception {
        var reservation = connect(member, study, session);
        clearTasks(session);
        long otherStudy = createStudy();
        long otherSession = startSession(otherStudy);

        rejects(leaveLive(register(), study, session, reservation), StudyErrorCode.STUDY_NOT_FOUND);
        rejects(leaveLive(member, otherStudy, otherSession, reservation), StudyErrorCode.STUDY_NOT_FOUND);
        rejects(leaveLive(member, Long.MAX_VALUE, session, reservation), StudyErrorCode.STUDY_NOT_FOUND);
        rejects(leaveLive(member, study, otherSession, reservation), SessionErrorCode.MISSING);
        rejects(leaveLive(member, study, Long.MAX_VALUE, reservation), SessionErrorCode.MISSING);

        assertThat(seatsOf(session)).isEqualTo(Map.of(member, reservation));
        assertThat(tasksOf(session)).isEmpty();
    }

    @Test
    void leavingRequiresAMemberLoginAndACsrfToken() throws Exception {
        var reservation = connect(member, study, session);
        clearTasks(session);
        var body = body(reservation);

        send(study, session, body, csrf()).andExpect(status().isUnauthorized());
        send(study, session, body, login(member)).andExpect(status().isForbidden());
        send(study, session, body, user("guest").roles("GUEST"), csrf()).andExpect(status().isForbidden());

        assertThat(seatsOf(session)).isEqualTo(Map.of(member, reservation));
        assertThat(tasksOf(session)).isEmpty();
    }

    /** 새 기기가 접속했는지와 관계없이 옛 기기만 바로 끊는다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void confirmedSwitchDisconnectsOnlyTheOldDeviceAtOnce(boolean newDeviceConnected) {
        var old = connect(member, study, session);
        clearTasks(session);
        assertThat(liveEntry.join(member, study, session, false, UUID.randomUUID(), null))
                .isEqualTo(new SessionSeatDecision.SwitchRequired(old));
        assertThat(tasksOf(session)).as("전환을 확인하기 전").isEmpty();

        var current = switchDevice(member, study, session, old);
        assertThat(tasksOf(session)).containsExactly(member);
        var connections = new ArrayList<>(List.of(connection(member, old)));
        if (newDeviceConnected) {
            assertThat(liveEntry.confirmReservation(member, study, session, current, JOINED_AT_MS + 1)).isTrue();
            connections.add(connection(member, current));
        }
        when(rooms.listConnections(session)).thenReturn(connections);
        disconnects.processDue();

        assertThat(removals()).containsExactly(connection(member, old));
        assertThat(seatsOf(session)).isEqualTo(Map.of(member, current));
        assertThat(tasksOf(session)).isEmpty();
    }

    /** 참가 알림을 놓치면 접속해 있어도 예약이 만료된다. 다시 입장하면 연결이 둘이 된다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void reenteringAfterTheReservationExpiredDisconnectsOnlyTheOldDevice(boolean seatTakenByAnother) {
        var old = reserve(member, study, session);
        expire(member);
        var expectedSeats = new HashMap<Long, UUID>();
        if (seatTakenByAnother) {
            expectedSeats.put(leader, connect(leader, study, session));
            assertThat(seatsOf(session)).as("만료된 자리를 다른 회원이 가져갔다").isEqualTo(expectedSeats);
        }
        clearTasks(session);

        var current = connect(member, study, session);
        expectedSeats.put(member, current);
        var connections = new ArrayList<>(List.of(connection(member, old)));
        expectedSeats.forEach((user, reservation) -> connections.add(connection(user, reservation)));
        when(rooms.listConnections(session)).thenReturn(connections);
        disconnects.processDue();

        assertThat(removals()).containsExactly(connection(member, old));
        assertThat(seatsOf(session)).isEqualTo(expectedSeats);
        assertThat(tasksOf(session)).isEmpty();
    }

    @Test
    void requestsThatReturnTheExistingReservationNeedNoDisconnect() {
        var device = UUID.randomUUID();
        var reserved = (SessionSeatDecision.Reserved) liveEntry.join(member, study, session, false, device, null);
        clearTasks(session);

        assertThat(liveEntry.join(member, study, session, false, device, null)).isEqualTo(reserved);
        assertThat(tasksOf(session)).as("접속하기 전").isEmpty();

        var reservation = reserved.reservationId();
        assertThat(liveEntry.confirmReservation(member, study, session, reservation, JOINED_AT_MS)).isTrue();
        assertThat(liveEntry.join(member, study, session, false, device, null))
                .isEqualTo(new SessionSeatDecision.Connected(reservation));
        assertThat(tasksOf(session)).as("접속한 뒤").isEmpty();
    }

    /** 참가 알림이 늦으면 접속한 뒤에도 예약이 만료된 것으로 보일 수 있다. */
    @Test
    void connectionOfTheCurrentSeatIsKeptEvenIfItsReservationExpired() {
        var current = reserve(member, study, session);
        expire(member);
        tasks.enqueueMember(session, member);
        when(rooms.listConnections(session)).thenReturn(List.of(connection(member, current)));

        disconnects.processDue();

        assertThat(removals()).isEmpty();
        assertThat(tasksOf(session)).isEmpty();
    }

    @Test
    void endingDeletesTheRoomOnceIfAnyoneEverEnteredEvenIfNobodyRemains() {
        var reservation = connect(member, study, session);
        clearTasks(session);
        assertThat(liveEntry.releaseReservation(member, session, reservation, JOINED_AT_MS)).isTrue();

        sessions.end(leader, study, session);
        sessions.end(leader, study, session);

        assertThat(tasksOf(session)).containsExactly(ROOM);
    }

    @Test
    void endingASessionNobodyEnteredNeedsNoRoomDeletion() {
        sessions.end(leader, study, session);

        assertThat(tasksOf(session)).isEmpty();
    }

    @Test
    void rolledBackChangesLeaveNoTasks() {
        var reservation = connect(member, study, session);
        clearTasks(session);
        var changes = Map.<String, Runnable>of(
                "입장", () -> reserve(leader, study, session),
                "스터디 나가기", () -> studies.leave(member, study),
                "화상 나가기", () -> liveEntry.leave(member, study, session, reservation),
                "기기 전환", () -> switchDevice(member, study, session, reservation),
                "회차 종료", () -> sessions.end(leader, study, session));

        changes.forEach((name, change) -> {
            transactions.executeWithoutResult(status -> {
                change.run();
                assertThat(tasksOf(session)).as(name).hasSize(1);
                status.setRollbackOnly();
            });
            assertThat(tasksOf(session)).as(name).isEmpty();
            assertThat(seatsOf(session)).as(name).isEqualTo(Map.of(member, reservation));
        });
    }

    @Test
    void liveAccessRequiresTheCallersTransaction() {
        connect(member, study, session);

        assertThatThrownBy(() -> liveAccess.leave(member, List.of(study))).isInstanceOf(IllegalTransactionStateException.class);

        assertThat(seatsOf(session)).containsKey(member);
    }

    /** LiveKit이 멈추거나 실패해도 요청의 결과와 응답 시간이 달라지지 않는다. */
    @Test
    void requestsDoNotCallLiveKit() throws Exception {
        accepts(leaveLive(member, study, session, connect(member, study, session)));
        switchDevice(member, study, session, connect(member, study, session));
        studies.leave(member, study);
        sessions.end(leader, study, session);

        verify(rooms, never()).listConnections(anyLong());
        verify(rooms, never()).disconnect(anyLong(), any(), any());
        verify(rooms, never()).deleteRoom(anyLong());
        assertThat(removals()).isEmpty();
    }

    /** 조회하는 사이 회원이 다시 입장했다. 조회 전에 읽은 자리로 판단하면 새 연결을 끊는다. */
    @Test
    void connectionOfASeatTakenDuringTheLookupIsKept() {
        tasks.enqueueMember(session, member);
        long first = taskIds(session).getFirst();
        when(rooms.listConnections(session)).thenAnswer(call -> List.of(connection(member, connect(member, study, session))));

        disconnects.processDue();

        assertThat(removals()).isEmpty();
        assertThat(seatsOf(session)).containsOnlyKeys(member);
        assertThat(taskIds(session)).as("다시 입장하며 생긴 작업은 다음에 처리한다").doesNotContain(first);
    }

    @Test
    void taskRequestedWhileTheSameMemberIsProcessedRemains() {
        tasks.enqueueMember(session, member);
        long first = taskIds(session).getFirst();
        when(rooms.listConnections(session)).thenAnswer(call -> {
            tasks.enqueueMember(session, member);
            return List.of();
        });

        disconnects.processDue();

        assertThat(taskIds(session)).singleElement().satisfies(id -> assertThat(id).isNotEqualTo(first));
    }

    /** 서버 두 대가 같은 작업을 읽고, 한쪽이 끝낸 뒤 다른 쪽이 실패한다. */
    @Test
    void lateFailureOfAnotherServerNeitherRevivesTheTaskNorTouchesANewerOne() throws Exception {
        tasks.enqueueMember(session, member);
        var slowIsWaiting = new CountDownLatch(1);
        var releaseSlow = new CountDownLatch(1);
        var lookups = new AtomicInteger();
        when(rooms.listConnections(session)).thenAnswer(call -> {
            if (lookups.incrementAndGet() > 1) {
                return List.of();
            }
            slowIsWaiting.countDown();
            assertThat(releaseSlow.await(10, TimeUnit.SECONDS)).isTrue();
            throw new IllegalStateException("LiveKit 요청 실패");
        });

        try (var servers = Executors.newFixedThreadPool(2)) {
            var slow = servers.submit(disconnects::processDue);
            try {
                assertThat(slowIsWaiting.await(10, TimeUnit.SECONDS)).isTrue();
                servers.submit(disconnects::processDue).get(10, TimeUnit.SECONDS);
                assertThat(lookups).as("두 서버가 같은 작업을 처리했다").hasValue(2);
                assertThat(tasksOf(session)).isEmpty();

                tasks.enqueueMember(session, member);
                var newer = db.queryForList("select * from live_disconnect_tasks where session_id=?", session);
                releaseSlow.countDown();
                slow.get(10, TimeUnit.SECONDS);

                assertThat(db.queryForList("select * from live_disconnect_tasks where session_id=?", session)).isEqualTo(newer);
            } finally {
                releaseSlow.countDown();
            }
        }
    }

    /** 트랜잭션이나 DB 연결을 잡은 채 LiveKit을 기다리면, LiveKit이 멈출 때 다른 요청이 쓸 연결이 줄어든다. */
    @Test
    void liveKitIsCalledWithoutHoldingADatabaseConnection() {
        connect(member, study, session);
        clearTasks(session);
        tasks.enqueueMember(session, leader);
        tasks.enqueueRoom(session);
        var holding = new ArrayList<Boolean>();
        when(rooms.listConnections(session)).thenAnswer(call -> {
            holding.add(holdsConnection());
            return List.of(connection(leader, UUID.randomUUID()));
        });
        doAnswer(call -> holding.add(holdsConnection())).when(rooms).remove(eq(session), any());
        doAnswer(call -> holding.add(holdsConnection())).when(rooms).deleteRoom(session);

        disconnects.processDue();

        assertThat(holding).containsExactly(false, false, false);
    }

    @Test
    void failedTaskIsRetriedTenSecondsLater() {
        tasks.enqueueRoom(session);
        doThrow(new IllegalStateException("LiveKit 요청 실패")).when(rooms).deleteRoom(session);

        var before = databaseTime();
        disconnects.processDue();
        var after = databaseTime();

        var nextAttempt = db.queryForObject("select next_attempt_at from live_disconnect_tasks where session_id=?",
                LocalDateTime.class, session);
        assertThat(nextAttempt).isBetween(before.plusSeconds(10), after.plusSeconds(10));
        assertThat(tasks.findDue()).extracting(LiveDisconnectTasks.Task::sessionId).doesNotContain(session);
    }

    @Test
    void dueTasksAreFoundOldestFirstUpToOneHundred() {
        for (int i = 0; i < 101; i++) {
            tasks.enqueueMember(session, member);
        }
        // 다른 작업이 남아 있어도 앞에 오도록 오래된 시각을 쓴다. 가장 나중에 넣은 작업의 시각이 가장 이르다.
        db.update("update live_disconnect_tasks set next_attempt_at='2000-01-02' where session_id=?", session);
        var ids = taskIds(session);
        db.update("update live_disconnect_tasks set next_attempt_at='2000-01-01' where id=?", ids.getLast());
        db.update("update live_disconnect_tasks set next_attempt_at=current_timestamp(6) + interval 1 minute where id=?",
                ids.getFirst());
        tasks.enqueueRoom(session);
        long room = taskIds(session).getLast();
        db.update("update live_disconnect_tasks set next_attempt_at='2000-01-03' where id=?", room);

        var expected = new ArrayList<LiveDisconnectTasks.Task>();
        expected.add(new LiveDisconnectTasks.Task(ids.getLast(), session, member));
        ids.subList(1, 100).forEach(id -> expected.add(new LiveDisconnectTasks.Task(id, session, member)));
        assertThat(tasks.findDue()).isEqualTo(expected);

        tasks.complete(ids.get(1));
        assertThat(tasks.findDue().getLast()).isEqualTo(new LiveDisconnectTasks.Task(room, session, null));
    }

    @Test
    void processingIsScheduledWithAOneSecondDelayAndTheSchedulerHasThreeThreads(
            @Autowired List<ScheduledTaskHolder> holders, @Value("${spring.task.scheduling.pool.size:1}") int poolSize) {
        assertThat(holders).flatExtracting(ScheduledTaskHolder::getScheduledTasks)
                .filteredOn(task -> task.toString().endsWith("LiveDisconnectService.processDue"))
                .singleElement().satisfies(task -> assertThat(task.getTask()).isInstanceOfSatisfying(FixedDelayTask.class,
                        delay -> assertThat(delay.getIntervalDuration()).isEqualTo(Duration.ofSeconds(1))));
        assertThat(poolSize).isEqualTo(3);
    }

    /** 순서가 섞이면 같은 회차들을 잠그는 다른 요청과 교착될 수 있다. */
    @Test
    void leavingLocksSessionsInIdOrderAndBeforeTheirSeats() throws Exception {
        long laterStudy = createStudy();
        addToStudy(laterStudy, member);
        // 스터디 ID 순서와 회차 ID 순서를 반대로 만든다.
        long first = startSession(laterStudy);
        sessions.end(leader, study, session);
        long second = startSession(study);
        connect(member, laterStudy, first);
        connect(member, study, second);

        try (var worker = Executors.newSingleThreadExecutor()) {
            var leaving = transactions.execute(status -> {
                lockSession(first, "");
                var pending = worker.submit(() -> transactions.executeWithoutResult(inner ->
                        liveAccess.leave(member, List.of(study, laterStudy))));
                // 나가기가 이 트랜잭션의 잠금을 기다리기 시작한 뒤, 아직 잠그면 안 되는 행을 확인한다.
                await().pollInSameThread().pollInterval(Duration.ofMillis(20)).atMost(Duration.ofSeconds(10))
                        .failFast("회차의 잠금을 기다리지 않고 끝났다", pending::isDone)
                        .until(() -> db.queryForObject("""
                                select count(*) from performance_schema.data_lock_waits
                                where blocking_thread_id=ps_current_thread_id()
                                """, Integer.class) > 0);
                assertThatCode(() -> {
                    lockSession(second, " nowait");
                    for (long locked : List.of(first, second)) {
                        db.queryForList("select seat_no from session_entry_seats where session_id=? for update nowait", locked);
                    }
                }).doesNotThrowAnyException();
                return pending;
            });
            leaving.get(10, TimeUnit.SECONDS);
        }
        assertThat(seatsOf(first)).isEmpty();
        assertThat(seatsOf(second)).isEmpty();
    }

    private void expire(long userId) {
        db.update("update session_entry_seats set expires_at=utc_timestamp(6) - interval 1 minute where session_id=? and user_id=?",
                session, userId);
    }

    /** 준비하며 입장할 때 생긴 작업을 지워, 확인하려는 동작이 남긴 작업만 보이게 한다. */
    private void clearTasks(long sessionId) {
        db.update("delete from live_disconnect_tasks where session_id=?", sessionId);
    }

    private static LiveRoomClient.Connection connection(long userId, UUID reservationId) {
        return new LiveRoomClient.Connection(userId, reservationId);
    }

    /** 이 회차에서 제거를 요청한 연결. */
    private List<LiveRoomClient.Connection> removals() {
        var removed = ArgumentCaptor.forClass(LiveRoomClient.Connection.class);
        verify(rooms, atLeast(0)).remove(eq(session), removed.capture());
        return removed.getAllValues();
    }

    private boolean holdsConnection() {
        return TransactionSynchronizationManager.hasResource(db.getDataSource());
    }

    private void lockSession(long id, String option) {
        db.queryForObject("select id from study_sessions where id=? for update" + option, Long.class, id);
    }

    private long register() {
        long id = registration.registerEmail(UUID.randomUUID() + "@example.test", "{noop}" + PASSWORD, "참가자");
        accounts.add(id);
        return id;
    }

    private long createStudy() {
        return studies.create(leader, new StudyCreateIn("스터디", "학습", null, Map.of())).id();
    }

    private void addToStudy(long studyId, long userId) {
        db.update("insert into study_members(study_id,user_id) values (?,?)", studyId, userId);
    }

    private long createSession(long studyId) {
        return sessions.create(leader, studyId, UUID.randomUUID(),
                new SessionCreateIn("회차", "목표", null, null, null, null)).id();
    }

    private long startSession(long studyId) {
        long id = createSession(studyId);
        sessions.start(leader, studyId, id);
        return id;
    }

    private UUID reserve(long userId, long studyId, long sessionId) {
        return ((SessionSeatDecision.Reserved) liveEntry.join(
                userId, studyId, sessionId, false, UUID.randomUUID(), null)).reservationId();
    }

    private UUID connect(long userId, long studyId, long sessionId) {
        var reservation = reserve(userId, studyId, sessionId);
        assertThat(liveEntry.confirmReservation(userId, studyId, sessionId, reservation, JOINED_AT_MS)).isTrue();
        return reservation;
    }

    private UUID switchDevice(long userId, long studyId, long sessionId, UUID current) {
        return ((SessionSeatDecision.Reserved) liveEntry.join(
                userId, studyId, sessionId, false, UUID.randomUUID(), current)).reservationId();
    }

    private Map<Long, UUID> seatsOf(long sessionId) {
        return db.query("select user_id, reservation_id from session_entry_seats where session_id=? and user_id is not null",
                rows -> {
                    var seats = new HashMap<Long, UUID>();
                    while (rows.next()) {
                        seats.put(rows.getLong("user_id"), UUID.fromString(rows.getString("reservation_id")));
                    }
                    return seats;
                }, sessionId);
    }

    /** 회원 작업은 회원 ID로, 방 삭제 작업은 {@link #ROOM}으로 나타낸다. */
    private List<Object> tasksOf(long sessionId) {
        return db.query("select user_id from live_disconnect_tasks where session_id=? order by id", (row, index) -> {
            Object userId = row.getObject("user_id", Long.class);
            return userId == null ? ROOM : userId;
        }, sessionId);
    }

    private List<Long> taskIds(long sessionId) {
        return db.queryForList("select id from live_disconnect_tasks where session_id=? order by id", Long.class, sessionId);
    }

    private LocalDateTime databaseTime() {
        return db.queryForObject("select current_timestamp(6)", LocalDateTime.class);
    }

    private static String body(UUID reservationId) {
        return "{\"reservationId\":\"%s\"}".formatted(reservationId);
    }

    private static RequestPostProcessor login(long userId) {
        return user(new LoginUserDetails(new LoginAccount(userId, "member@example.test", null, "USER", true)));
    }

    private ResultActions leaveLive(long userId, long studyId, long sessionId, UUID reservationId) throws Exception {
        return send(studyId, sessionId, body(reservationId), login(userId), csrf());
    }

    private ResultActions send(long studyId, long sessionId, String body, RequestPostProcessor... processors) throws Exception {
        var request = post("/api/studies/{study}/sessions/{session}/live/leave", studyId, sessionId)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        for (var processor : processors) {
            request.with(processor);
        }
        return mvc.perform(request);
    }

    private static void accepts(ResultActions result) throws Exception {
        result.andExpect(status().isOk()).andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    private static void rejects(ResultActions result, ErrorCode code) throws Exception {
        result.andExpect(status().is(code.getHttpStatus().value())).andExpect(jsonPath("$.code").value(code.getCode()));
    }
}
