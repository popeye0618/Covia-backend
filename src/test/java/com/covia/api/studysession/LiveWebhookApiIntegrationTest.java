package com.covia.api.studysession;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.error.CommonErrorCode;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionJoinIn;
import com.covia.api.studysession.dto.SessionJoinOut;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.error.SessionErrorCode;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
class LiveWebhookApiIntegrationTest {
    static final String KEY = "test-only-api-key";
    static final String SECRET = "test-only-api-secret-that-is-not-used-anywhere-else";
    private static final String WEBHOOK = "/api/livekit/webhook";

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transactions;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired LiveJoinService liveJoin;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired UserRegistration registration;
    @Autowired WebApplicationContext web;
    @MockitoBean LiveRoomClient rooms;
    private MockMvc mvc;
    private long leader;
    private long member;
    private long study;
    private long session;
    private final List<Long> accounts = new ArrayList<>();

    /** 발급된 참가 토큰으로 맺은 연결. 다시 접속하면 sid만 달라진다. */
    private record Connection(long userId, UUID reservationId, String token, String room, String identity,
                              String metadata, String sid) {
        Connection reconnected() {
            return new Connection(userId, reservationId, token, room, identity, metadata, newSid());
        }

        static String newSid() {
            return "PA_" + UUID.randomUUID();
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

        assertConfirmed(first);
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
        var next = connect(waiting);
        var late = lost.reconnected();
        accepts(event("participant_joined", late, null));

        verify(rooms).disconnect(session, member, late.sid());
        assertConfirmed(next);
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

        verify(rooms).disconnect(session, member, returned.sid());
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
        verify(rooms).disconnect(session, member, returned.sid());
        accepts(event("participant_left", returned, "PARTICIPANT_REMOVED"));
        assertThat(seatOf(member)).isEqualTo(pending);

        accepts(event("participant_joined", current, null));
        accepts(event("participant_left", old, "CONNECTION_TIMEOUT"));
        accepts(event("participant_left", old, "PARTICIPANT_REMOVED"));
        assertThat(liveEntry.holdReservation(member, session, old.reservationId())).isFalse();
        assertConfirmed(current);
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

    @Test
    void lostConnectionOfAWithdrawnMemberStillHoldsAndThenFreesTheSeat() throws Exception {
        var connection = connect(member);
        db.update("update users set status='WITHDRAWN' where id=?", member);

        accepts(event("participant_left", connection, "CONNECTION_TIMEOUT"));

        assertHeldForTwoMinutes(connection);
    }

    @Test
    void failedFirstConnectionDoesNotExtendTheReservation() throws Exception {
        var connection = enter(member);
        expireAfterSeconds(member, 30);
        var reserved = seatOf(member);

        accepts(event("participant_connection_aborted", connection, "JOIN_FAILURE"));
        assertThat(liveEntry.holdReservation(member, session, connection.reservationId())).isFalse();

        assertThat(seatOf(member)).isEqualTo(reserved);
    }

    @Test
    void connectionToAnUnknownSessionIsDisconnected() throws Exception {
        var connection = enter(member);
        db.update("delete from study_sessions where id=?", session);

        accepts(event("participant_joined", connection, null));

        verify(rooms).disconnect(session, member, connection.sid());
    }

    @Test
    void failedDisconnectIsAServerErrorSoThatTheRepeatedEventCanSucceed() throws Exception {
        var connection = connect(member).reconnected();
        liveEntry.releaseReservation(member, session, connection.reservationId());
        var joined = event("participant_joined", connection, null);
        doThrow(new IllegalStateException("LiveKit 요청 실패")).when(rooms).disconnect(anyLong(), anyLong(), any());

        rejects(send(joined, sign(joined)), CommonErrorCode.INTERNAL_ERROR);

        doNothing().when(rooms).disconnect(anyLong(), anyLong(), any());
        accepts(joined);
        verify(rooms, times(2)).disconnect(session, member, connection.sid());
    }

    @Test
    void disconnectRunsOutsideADatabaseTransaction() throws Exception {
        var connection = enter(member);
        liveEntry.releaseReservation(member, session, connection.reservationId());
        var inTransaction = new AtomicBoolean(true);
        doAnswer(call -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(rooms).disconnect(anyLong(), anyLong(), any());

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
                var pending = worker.submit(() ->
                        liveEntry.holdReservation(member, session, connection.reservationId()));
                // 회차를 잠근 동안에는 끝나지 않고, 기다리면서 자리를 먼저 잠그지도 않는다.
                assertThatThrownBy(() -> pending.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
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
        long id = registration.registerEmail(UUID.randomUUID() + "@example.test", "{noop}fixture", "참가자");
        accounts.add(id);
        return id;
    }

    private long addMember() {
        long id = register();
        db.update("insert into study_members(study_id,user_id) values (?,?)", study, id);
        return id;
    }

    /** 자리를 예약하고 토큰을 받는다. 연결의 방·identity·metadata는 발급된 토큰의 값이다. */
    private Connection enter(long userId, UUID device, UUID confirmedReservationId) throws Exception {
        var out = liveJoin.join(userId, study, session, new SessionJoinIn(device, false, confirmedReservationId));
        assertThat(out.status()).isEqualTo(SessionJoinOut.Status.READY);
        var claims = LiveTokenVerifier.verify(out.participantToken(), SECRET);
        return new Connection(userId, out.reservationId(), out.participantToken(),
                (String) ((Map<?, ?>) claims.get("video")).get("room"), (String) claims.get("sub"),
                (String) claims.get("metadata"), Connection.newSid());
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
                select seat_no, device_id, reservation_id, expires_at from session_entry_seats
                where session_id=? and user_id=?
                """, session, userId);
    }

    private boolean hasSeat(long userId) {
        return db.queryForObject("select count(*) from session_entry_seats where session_id=? and user_id=?",
                Integer.class, session, userId) == 1;
    }

    private void assertConfirmed(Connection connection) {
        assertThat(seatOf(connection.userId())).containsEntry("reservation_id", connection.reservationId().toString())
                .containsEntry("expires_at", null);
    }

    private void assertHeldForTwoMinutes(Connection connection) {
        assertThat(seatOf(connection.userId())).containsEntry("reservation_id", connection.reservationId().toString());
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
        verify(rooms).disconnect(session, connection.userId(), connection.sid());
        accepts(event("participant_left", connection, "PARTICIPANT_REMOVED"));
        assertThat(hasSeat(connection.userId())).isFalse();
    }

    private static String event(String event, Connection connection, String reason) {
        return LiveWebhook.participantEvent(event, connection.room(), connection.identity(), connection.sid(),
                connection.metadata(), reason);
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
