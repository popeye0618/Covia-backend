package com.covia.api.studysession;

import com.covia.api.auth.dto.WithdrawalIn;
import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.auth.service.WithdrawalService;
import com.covia.api.global.error.CommonErrorCode;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionJoinIn;
import com.covia.api.studysession.dto.SessionJoinOut;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.service.LiveDisconnectService;
import com.covia.api.studysession.service.LiveJoinService;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.study-session.start-enabled=true",
        "app.study.lifecycle-enabled=true",
        "app.livekit.url=wss://live.example.test",
        "app.livekit.api-key=" + LiveWebhookApiIntegrationTest.KEY,
        "app.livekit.api-secret=" + LiveWebhookApiIntegrationTest.SECRET
})
// 예약 실행이 아래 LiveRoomClient mock을 함께 부르면 호출 검증이 가끔 실패하므로 멈춘다.
@MockitoBean(types = TaskScheduler.class)
class LiveWebhookApiIntegrationTest {
    static final String KEY = "test-only-api-key";
    static final String SECRET = "test-only-api-secret-that-is-not-used-anywhere-else";
    private static final String PASSWORD = "fixture";
    private static final String WEBHOOK = "/api/livekit/webhook";

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transactions;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired LiveJoinService liveJoin;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired LiveDisconnectService disconnects;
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

    /** 발급된 참가 토큰으로 맺은 연결. 다시 접속하면 sid가 달라지고 접속 시각이 커진다. */
    private record Connection(long userId, UUID reservationId, String token, String room, String identity,
                              String sid, long joinedAtMs) {
        private static final AtomicLong CLOCK = new AtomicLong(1_797_987_854_195L);

        Connection(long userId, UUID reservationId, String token, String room, String identity) {
            // 같은 초에 다시 접속해도 구분되도록 1ms씩만 늘린다.
            this(userId, reservationId, token, room, identity,
                    "PA_" + UUID.randomUUID(), CLOCK.incrementAndGet());
        }

        Connection reconnected() {
            return new Connection(userId, reservationId, token, room, identity);
        }

        /** 서버가 연결을 제거할 때 가리키는 대상. */
        LiveRoomClient.Connection target() {
            return new LiveRoomClient.Connection(userId, reservationId);
        }
    }

    @BeforeEach
    void fixture() {
        mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        leader = register();
        study = studies.create(leader, new StudyCreateIn("스터디", "학습", null, Map.of())).id();
        member = addMember();
        session = sessions.create(leader, study, UUID.randomUUID(),
                new SessionCreateIn("회차", "목표", null, null, null, null)).id();
        sessions.start(leader, study, session);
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
    void joiningWithTheIssuedTokenConfirmsTheSeatEvenWhenTheEventIsRepeated() throws Exception {
        var connection = enter(member);
        var joined = event("participant_joined", connection, null);

        accepts(joined).andExpect(jsonPath("$.code").value("COM_SUC-001"));
        accepts(joined);

        assertConfirmed(connection);
        verifyNoInteractions(rooms);
    }

    /** 웹 클라이언트는 전체 재연결을 할 때도 직접 나갈 때와 같은 CLIENT_INITIATED를 먼저 보낸다. */
    @ParameterizedTest
    @ValueSource(strings = {"DUPLICATE_IDENTITY", "CLIENT_INITIATED"})
    void reconnectingWithTheSameReservationKeepsTheSeat(String reason) throws Exception {
        var first = connect(member);
        var second = first.reconnected();

        accepts(event("participant_left", first, reason));
        assertHeldForTwoMinutes(first);
        accepts(event("participant_joined", second, null));

        assertConfirmed(second);
        verifyNoInteractions(rooms);
    }

    @Test
    void lostConnectionHoldsTheSeatForTwoMinutesAndThenLetsAnotherMemberIn() throws Exception {
        var lost = connect(member);
        fillOtherSeats();
        long waiting = addMember();
        var left = event("participant_left", lost, "CONNECTION_TIMEOUT");

        accepts(left);
        assertHeldForTwoMinutes(lost);
        assertRoomFull(waiting);

        // 같은 알림이 다시 와도 맡아 두는 시간은 늘어나지 않는다.
        expireAfterSeconds(member, 30);
        var held = seatOf(member);
        accepts(left);
        assertThat(seatOf(member)).isEqualTo(held);

        expireAfterSeconds(member, -1);
        var expired = seatOf(member);
        var late = lost.reconnected();
        accepts(event("participant_joined", late, null));
        verify(rooms).disconnect(session, late.target(), late.sid());
        assertThat(seatOf(member)).isEqualTo(expired);

        assertConfirmed(connect(waiting));
        assertThat(hasSeat(member)).isFalse();
    }

    @Test
    void removalByTheServerFreesTheSeatAtOnceAndTheOldTokenCannotTakeItBack() throws Exception {
        var connection = connect(member);
        fillOtherSeats();
        long waiting = addMember();
        assertRoomFull(waiting);
        var left = event("participant_left", connection, "PARTICIPANT_REMOVED");

        accepts(left);
        assertThat(hasSeat(member)).isFalse();
        var next = connect(waiting);
        accepts(left);
        var returned = connection.reconnected();
        accepts(event("participant_joined", returned, null));

        verify(rooms).disconnect(session, returned.target(), returned.sid());
        assertConfirmed(next);
    }

    @Test
    void afterSwitchingDevicesTheOldTokenIsDisconnectedWithoutAffectingTheNewSeat() throws Exception {
        var old = connect(member);
        var current = enter(member, UUID.randomUUID(), old.reservationId());
        var pending = seatOf(member);
        var returned = old.reconnected();

        accepts(event("participant_left", old, "CONNECTION_TIMEOUT"));
        accepts(event("participant_joined", returned, null));
        verify(rooms).disconnect(session, returned.target(), returned.sid());
        accepts(event("participant_left", returned, "PARTICIPANT_REMOVED"));
        assertThat(seatOf(member)).isEqualTo(pending);

        accepts(event("participant_joined", current, null));
        var returnedAgain = old.reconnected();
        accepts(event("participant_joined", returnedAgain, null));
        verify(rooms).disconnect(session, old.target(), returnedAgain.sid());
        verifyNoMoreInteractions(rooms);
        accepts(event("participant_left", returnedAgain, "CONNECTION_TIMEOUT"));
        accepts(event("participant_left", returnedAgain, "PARTICIPANT_REMOVED"));
        assertThat(liveEntry.holdReservation(
                member, session, old.reservationId(), old.joinedAtMs())).isFalse();
        assertConfirmed(current);
    }

    /** 나가면서 남긴 작업이 옛 연결만 보고 제거를 요청하는 사이, 회원이 새 예약으로 접속한다. */
    @Test
    void rejoiningBeforeTheOldConnectionIsRemovedKeepsTheNewConnectionAndSeat() throws Exception {
        var old = connect(member);
        var room = new HashMap<>(Map.of(old.target(), old));
        liveEntry.leave(member, study, session, old.reservationId());
        when(rooms.isConfigured()).thenReturn(true);
        when(rooms.listConnections(session)).thenAnswer(call -> List.copyOf(room.keySet()));
        var rejoined = new AtomicReference<Connection>();
        doAnswer(call -> {
            var current = connect(member);
            rejoined.set(current);
            room.put(current.target(), current);
            // LiveKit은 요청이 가리키는 연결을 내보내고 종료 알림을 보낸다.
            var removed = room.remove(call.<LiveRoomClient.Connection>getArgument(1));
            accepts(event("participant_left", removed, "PARTICIPANT_REMOVED"));
            return null;
        }).when(rooms).remove(eq(session), any());

        disconnects.processDue();
        // 다시 입장하며 남긴 작업까지 처리해도 새 연결은 유지된다.
        disconnects.processDue();

        assertThat(room).containsOnlyKeys(rejoined.get().target());
        assertConfirmed(rejoined.get());
        assertThat(db.queryForObject("select count(*) from live_disconnect_tasks where session_id=?",
                Integer.class, session)).isZero();
    }

    @Test
    void bannedMemberIsDisconnected() throws Exception {
        var connection = enter(member);
        db.update("insert into session_entry_bans(session_id, user_id) values (?,?)", session, member);

        assertDisconnectedAndSeatReleased(connection);
    }

    @Test
    void memberWhoLeftTheStudyIsDisconnected() throws Exception {
        var connection = enter(member);
        studies.leave(member, study);

        assertDisconnectedAndSeatReleased(connection);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONNECTION_TIMEOUT", "PARTICIPANT_REMOVED"})
    void lateEndOfAWithdrawnMembersConnectionLeavesTheSeatEmpty(String reason) throws Exception {
        var connection = connect(member);
        withdrawal.withdraw(member, new WithdrawalIn(PASSWORD));
        assertThat(occupiedSeats()).isZero();

        accepts(event("participant_left", connection, reason));

        assertThat(occupiedSeats()).isZero();
    }

    @Test
    void connectionThatEndedBeforeItsJoinIsProcessedNeitherExtendsNorConfirmsTheReservation() throws Exception {
        var ended = enter(member);
        expireAfterSeconds(member, 30);
        var expiresAt = seatOf(member).get("expires_at");

        assertThat(liveEntry.holdReservation(member, session, ended.reservationId(), ended.joinedAtMs())).isFalse();
        accepts(event("participant_connection_aborted", ended, "JOIN_FAILURE"));
        accepts(event("participant_joined", ended, null));

        verify(rooms).disconnect(session, ended.target(), ended.sid());
        assertThat(seatOf(member)).containsEntry("expires_at", expiresAt)
                .containsEntry("connection_joined_at_ms", ended.joinedAtMs());

        var next = ended.reconnected();
        accepts(event("participant_joined", next, null));
        assertConfirmed(next);
    }

    @Test
    void lateJoinOfAnEndedConnectionDoesNotConfirmTheHeldSeatAgain() throws Exception {
        var ended = connect(member);
        accepts(event("participant_left", ended, "CONNECTION_TIMEOUT"));
        var held = seatOf(member);

        accepts(event("participant_joined", ended, null));

        assertThat(seatOf(member)).isEqualTo(held);
        verify(rooms).disconnect(session, ended.target(), ended.sid());
    }

    @Test
    void lateEventsOfAnOlderConnectionDoNotChangeTheSeatOfTheNewerOne() throws Exception {
        var older = connect(member);
        var newer = older.reconnected();
        accepts(event("participant_joined", newer, null));
        assertConfirmed(newer);

        accepts(event("participant_left", older, "DUPLICATE_IDENTITY"));
        assertConfirmed(newer);
        accepts(event("participant_left", older, "PARTICIPANT_REMOVED"));
        assertConfirmed(newer);
        verifyNoInteractions(rooms);
        accepts(event("participant_joined", older, null));
        assertConfirmed(newer);
        verify(rooms).disconnect(session, older.target(), older.sid());

        // 새 연결까지 끊겨 보류 중일 때도 옛 연결의 알림은 자리를 확정하거나 비우지 않는다.
        accepts(event("participant_left", newer, "CONNECTION_TIMEOUT"));
        var held = seatOf(member);
        accepts(event("participant_joined", older, null));
        accepts(event("participant_left", older, "PARTICIPANT_REMOVED"));
        assertThat(seatOf(member)).isEqualTo(held);
    }

    /** 새 연결의 joined보다 left가 먼저 처리된 경우다. */
    @Test
    void newerConnectionThatAlreadyEndedHoldsTheConfirmedSeat() throws Exception {
        var newer = connect(member).reconnected();

        accepts(event("participant_left", newer, "CONNECTION_TIMEOUT"));

        assertHeldForTwoMinutes(newer);
    }

    @Test
    void newReservationsAndEmptySeatsHaveNoConnectionRecord() throws Exception {
        var first = connect(member);
        var switched = enter(member, UUID.randomUUID(), first.reservationId());
        assertThat(seatOf(member)).containsEntry("connection_joined_at_ms", null);

        accepts(event("participant_joined", switched, null));
        accepts(event("participant_left", switched, "PARTICIPANT_REMOVED"));
        assertThat(hasSeat(member)).isFalse();
        assertThat(db.queryForObject("""
                select count(*) from session_entry_seats where session_id=? and connection_joined_at_ms is not null
                """, Integer.class, session)).isZero();

        var lost = connect(member);
        var seatNo = seatOf(member).get("seat_no");
        accepts(event("participant_left", lost, "CONNECTION_TIMEOUT"));
        expireAfterSeconds(member, -1);
        long next = addMember();
        enter(next);
        assertThat(seatOf(next)).containsEntry("seat_no", seatNo).containsEntry("connection_joined_at_ms", null);
    }

    /** V18 이전에 확정된 자리에는 연결 기록이 없다. */
    @Test
    void seatConfirmedBeforeConnectionsWereRecordedCanBeHeldOrReleased() throws Exception {
        var held = connect(member);
        var released = connect(addMember());
        db.update("update session_entry_seats set connection_joined_at_ms=null where session_id=?", session);

        accepts(event("participant_left", held, "CONNECTION_TIMEOUT"));
        accepts(event("participant_left", released, "PARTICIPANT_REMOVED"));

        assertHeldForTwoMinutes(held);
        assertThat(hasSeat(released.userId())).isFalse();
    }

    @Test
    void connectionToAnUnknownSessionIsDisconnected() throws Exception {
        var connection = enter(member);
        db.update("delete from study_sessions where id=?", session);

        accepts(event("participant_joined", connection, null));

        verify(rooms).disconnect(session, connection.target(), connection.sid());
    }

    @Test
    void failedDisconnectIsAServerErrorSoThatTheRepeatedEventCanSucceed() throws Exception {
        var connection = connect(member).reconnected();
        liveEntry.releaseReservation(member, session, connection.reservationId(), connection.joinedAtMs());
        var joined = event("participant_joined", connection, null);
        doThrow(new IllegalStateException("LiveKit 요청 실패")).when(rooms).disconnect(anyLong(), any(), any());

        rejects(send(joined, sign(joined)), CommonErrorCode.INTERNAL_ERROR);

        doNothing().when(rooms).disconnect(anyLong(), any(), any());
        accepts(joined);
        verify(rooms, times(2)).disconnect(session, connection.target(), connection.sid());
    }

    @Test
    void disconnectRunsOutsideADatabaseTransaction() throws Exception {
        var connection = enter(member);
        liveEntry.releaseReservation(member, session, connection.reservationId(), connection.joinedAtMs());
        var inTransaction = new AtomicBoolean(true);
        doAnswer(call -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(rooms).disconnect(anyLong(), any(), any());

        accepts(event("participant_joined", connection, null));

        assertThat(inTransaction).isFalse();
    }

    @Test
    void bodyIsVerifiedAsUtf8() throws Exception {
        var connection = enter(member);

        accepts(event("participant_joined", connection, null).replace("\"name\":\"member\"", "\"name\":\"김참가\""));

        assertConfirmed(connection);
    }

    @Test
    void invalidSignatureIsUnauthorizedAndChangesNothing() throws Exception {
        var connection = enter(member);
        var reserved = seatOf(member);
        var joined = event("participant_joined", connection, null);
        var left = event("participant_left", connection, "PARTICIPANT_REMOVED");

        rejects(send(joined, null), SessionErrorCode.INVALID_LIVE_SIGNATURE)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SES_ERR-019"))
                .andExpect(jsonPath("$.message").value("화상 서버 알림의 서명을 확인할 수 없습니다."));
        rejects(send(joined, sign(left)), SessionErrorCode.INVALID_LIVE_SIGNATURE);
        rejects(send("", sign("")), SessionErrorCode.INVALID_LIVE_SIGNATURE);
        // 회원이 받은 참가 토큰도 같은 키로 서명되어 있다.
        rejects(send(joined, connection.token()), SessionErrorCode.INVALID_LIVE_SIGNATURE);
        rejects(send(left, connection.token()), SessionErrorCode.INVALID_LIVE_SIGNATURE);

        assertThat(seatOf(member)).isEqualTo(reserved);
        verifyNoInteractions(rooms);
    }

    @Test
    void onlyPostingToTheWebhookIsOpenWithoutLoginAndCsrf() throws Exception {
        var login = user(new LoginUserDetails(new LoginAccount(member, "member@example.test", null, "USER", true)));

        mvc.perform(get(WEBHOOK)).andExpect(status().isUnauthorized());
        for (var method : List.of(HttpMethod.PUT, HttpMethod.DELETE)) {
            mvc.perform(request(method, WEBHOOK).with(login)).andExpect(status().isForbidden());
        }
        for (var path : List.of("/api/livekit", "/api/livekit/other", WEBHOOK + "/other",
                "/api/studies/" + study + "/sessions/" + session + "/live/join")) {
            mvc.perform(post(path).with(csrf())).andExpect(status().isUnauthorized());
            mvc.perform(post(path).with(login)).andExpect(status().isForbidden());
        }
    }

    @Test
    void holdLocksTheSessionBeforeTheSeat() throws Exception {
        var connection = connect(member);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var hold = transactions.execute(status -> {
                db.queryForObject("select id from study_sessions where id=? for update", Long.class, session);
                var pending = worker.submit(() -> liveEntry.holdReservation(
                        member, session, connection.reservationId(), connection.joinedAtMs()));
                // 보류 요청이 이 트랜잭션의 잠금을 기다리기 시작한 뒤, 자리를 먼저 잠그지 않았는지 확인한다.
                await().pollInSameThread().pollInterval(Duration.ofMillis(20)).atMost(Duration.ofSeconds(10))
                        .failFast("회차의 잠금을 기다리지 않고 끝났다", pending::isDone)
                        .until(() -> db.queryForObject("""
                                select count(*) from performance_schema.data_lock_waits
                                where blocking_thread_id=ps_current_thread_id()
                                """, Integer.class) > 0);
                assertThatCode(() -> db.queryForList(
                        "select seat_no from session_entry_seats where session_id=? for update nowait", session))
                        .doesNotThrowAnyException();
                return pending;
            });
            assertThat(hold.get(10, TimeUnit.SECONDS)).isTrue();
        }
        assertHeldForTwoMinutes(connection);
    }

    private long register() {
        long id = registration.registerEmail(UUID.randomUUID() + "@example.test", "{noop}" + PASSWORD, "참가자");
        accounts.add(id);
        return id;
    }

    private long addMember() {
        long id = register();
        db.update("insert into study_members(study_id,user_id) values (?,?)", study, id);
        return id;
    }

    /** 자리를 예약하고 토큰을 받는다. 연결의 방과 identity는 발급된 토큰의 값이다. */
    private Connection enter(long userId, UUID device, UUID confirmedReservationId) throws Exception {
        var out = liveJoin.join(userId, study, session, new SessionJoinIn(device, false, confirmedReservationId));
        assertThat(out.status()).isEqualTo(SessionJoinOut.Status.READY);
        var claims = LiveTokenVerifier.verify(out.participantToken(), SECRET);
        return new Connection(userId, out.reservationId(), out.participantToken(),
                (String) ((Map<?, ?>) claims.get("video")).get("room"), (String) claims.get("sub"));
    }

    private Connection enter(long userId) throws Exception {
        return enter(userId, UUID.randomUUID(), null);
    }

    private Connection connect(long userId) throws Exception {
        var connection = enter(userId);
        accepts(event("participant_joined", connection, null));
        assertConfirmed(connection);
        return connection;
    }

    private void fillOtherSeats() {
        for (int i = 0; i < 5; i++) {
            assertThat(liveEntry.join(addMember(), study, session, false, UUID.randomUUID(), null))
                    .isInstanceOf(SessionSeatDecision.Reserved.class);
        }
    }

    private void expireAfterSeconds(long userId, int seconds) {
        db.update("""
                update session_entry_seats set expires_at=utc_timestamp(6) + interval ? second
                where session_id=? and user_id=?
                """, seconds, session, userId);
    }

    private Map<String, Object> seatOf(long userId) {
        return db.queryForMap("""
                select seat_no, device_id, reservation_id, expires_at, connection_joined_at_ms from session_entry_seats
                where session_id=? and user_id=?
                """, session, userId);
    }

    private int occupiedSeats() {
        return db.queryForObject("select count(*) from session_entry_seats where session_id=? and user_id is not null",
                Integer.class, session);
    }

    private boolean hasSeat(long userId) {
        return db.queryForObject("select count(*) from session_entry_seats where session_id=? and user_id=?",
                Integer.class, session, userId) == 1;
    }

    private void assertConfirmed(Connection connection) {
        assertThat(seatOf(connection.userId())).containsEntry("reservation_id", connection.reservationId().toString())
                .containsEntry("expires_at", null)
                .containsEntry("connection_joined_at_ms", connection.joinedAtMs());
    }

    private void assertHeldForTwoMinutes(Connection connection) {
        assertThat(seatOf(connection.userId())).containsEntry("reservation_id", connection.reservationId().toString())
                .containsEntry("connection_joined_at_ms", connection.joinedAtMs());
        assertThat(db.queryForObject("""
                select timestampdiff(second, utc_timestamp(6), expires_at) from session_entry_seats
                where session_id=? and user_id=?
                """, Integer.class, session, connection.userId())).isBetween(110, 120);
    }

    private void assertRoomFull(long userId) {
        assertThatThrownBy(() -> enter(userId)).hasMessage(SessionErrorCode.ROOM_FULL.getDefaultMessage());
    }

    private void assertDisconnectedAndSeatReleased(Connection connection) throws Exception {
        accepts(event("participant_joined", connection, null));
        verify(rooms).disconnect(session, connection.target(), connection.sid());
        accepts(event("participant_left", connection, "PARTICIPANT_REMOVED"));
        assertThat(hasSeat(connection.userId())).isFalse();
    }

    private static String event(String event, Connection connection, String reason) {
        return LiveWebhook.participantEvent(event, connection.room(), connection.identity(), connection.sid(),
                connection.joinedAtMs(), reason);
    }

    private static String sign(String body) throws Exception {
        return LiveWebhook.sign(body, KEY, SECRET, Instant.now().plusSeconds(300));
    }

    private ResultActions accepts(String body) throws Exception {
        return send(body, sign(body)).andExpect(status().isOk());
    }

    /** LiveKit처럼 로그인과 CSRF 토큰 없이 보낸다. */
    private ResultActions send(String body, String authorization) throws Exception {
        var request = post(WEBHOOK).contentType("application/webhook+json").content(body);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return mvc.perform(request);
    }

    private static ResultActions rejects(ResultActions result, ErrorCode code) throws Exception {
        return result.andExpect(status().is(code.getHttpStatus().value()))
                .andExpect(jsonPath("$.code").value(code.getCode()));
    }
}
