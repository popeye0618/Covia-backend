package com.covia.api.studysession;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.error.CommonErrorCode;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionPlanUpdateIn;
import com.covia.api.studysession.enums.RecordingMode;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.study-session.start-enabled=true",
        "app.study.lifecycle-enabled=true",
        "app.livekit.url=" + LiveJoinApiIntegrationTest.URL,
        "app.livekit.api-key=" + LiveJoinApiIntegrationTest.KEY,
        "app.livekit.api-secret=" + LiveJoinApiIntegrationTest.SECRET
})
// 예약 실행은 이 테스트의 범위가 아니다. 실행되면 존재하지 않는 LiveKit을 호출하고 다른 테스트의 작업을 미룬다.
@MockitoBean(types = TaskScheduler.class)
class LiveJoinApiIntegrationTest {
    static final String URL = "wss://live.example.test";
    static final String KEY = "test-only-api-key";
    static final String SECRET = "test-only-api-secret-that-is-not-used-anywhere-else";

    @Autowired JdbcTemplate db;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired UserRegistration registration;
    @Autowired WebApplicationContext web;
    @Autowired JsonMapper json;
    private MockMvc mvc;
    private long leader;
    private long member;
    private long study;
    private final List<Long> accounts = new ArrayList<>();

    @BeforeEach
    void fixture() {
        mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        leader = register();
        study = createStudy();
        member = addMember();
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
    void readyResponseCarriesAVerifiableTokenForTheReservedSeat() throws Exception {
        long session = startSession(study);

        var response = request(member, session, deviceOnly(UUID.randomUUID())).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("COM_SUC-001"))
                .andReturn().getResponse().getContentAsString();

        var data = data(response);
        assertThat(data).containsOnlyKeys("status", "reservationId", "serverUrl", "participantToken", "tokenExpiresAt")
                .containsEntry("status", "READY")
                .containsEntry("serverUrl", URL)
                .containsEntry("reservationId", reservationOf(session, member));
        var expiresAt = db.queryForObject("select expires_at from session_entry_seats where session_id=? and user_id=?",
                LocalDateTime.class, session, member).toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        assertThat(Instant.parse((String) data.get("tokenExpiresAt"))).isEqualTo(expiresAt);

        var claims = LiveTokenVerifier.verify((String) data.get("participantToken"), SECRET);
        assertThat(LiveTokenVerifier.expiry(claims)).isEqualTo(expiresAt);
        assertThat(claims).containsEntry("iss", KEY)
                .containsEntry("sub", "member-" + member + "-" + data.get("reservationId"));
        assertThat(claims.get("video")).asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("room", "session-" + session);
        assertThat(response).doesNotContain(SECRET);
    }

    @Test
    void switchingDevicesRequiresConfirmingTheCurrentReservation() throws Exception {
        long session = startSession(study);
        var original = data(request(member, session, deviceOnly(UUID.randomUUID())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READY")));
        var newDevice = UUID.randomUUID();

        var challenge = data(request(member, session, deviceOnly(newDevice)).andExpect(status().isOk()));
        assertThat(challenge).isEqualTo(Map.of(
                "status", "SWITCH_REQUIRED", "reservationId", original.get("reservationId")));
        assertThat(reservationOf(session, member)).isEqualTo(original.get("reservationId"));

        var switched = data(request(member, session, """
                {"deviceId":"%s","confirmedReservationId":"%s"}
                """.formatted(newDevice, challenge.get("reservationId"))).andExpect(status().isOk()));
        assertThat(switched).containsEntry("status", "READY")
                .containsEntry("reservationId", reservationOf(session, member));
        assertThat(switched.get("reservationId")).isNotEqualTo(original.get("reservationId"));
        assertThat(LiveTokenVerifier.verify((String) switched.get("participantToken"), SECRET))
                .containsEntry("sub", "member-" + member + "-" + switched.get("reservationId"));
    }

    @Test
    void missingDeviceIdIsRejected() throws Exception {
        long session = startSession(study);
        rejects(request(member, session, "{\"recordingConsent\":true}"), CommonErrorCode.INVALID_INPUT);
    }

    @Test
    void nonMemberCannotFindTheStudy() throws Exception {
        long session = startSession(study);
        rejects(request(register(), session, deviceOnly(UUID.randomUUID())), StudyErrorCode.STUDY_NOT_FOUND);
    }

    @Test
    void sessionOfAnotherStudyIsNotFoundAndGetsNoSeat() throws Exception {
        long otherSession = startSession(createStudy());
        rejects(request(member, otherSession, deviceOnly(UUID.randomUUID())), SessionErrorCode.MISSING);
        assertThat(occupiedSeats(otherSession)).isZero();
    }

    @Test
    void onlySessionsInProgressCanBeJoined() throws Exception {
        long session = createSession(study);
        rejects(request(member, session, deviceOnly(UUID.randomUUID())), SessionErrorCode.PHASE);
        sessions.start(leader, study, session);
        sessions.end(leader, study, session);
        rejects(request(member, session, deviceOnly(UUID.randomUUID())), SessionErrorCode.PHASE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"recordingConsent\":null", ",\"recordingConsent\":false"})
    void recordedSessionRejectsMissingConsent(String consent) throws Exception {
        long session = startRecordedSession();
        rejects(request(member, session, "{\"deviceId\":\"%s\"%s}".formatted(UUID.randomUUID(), consent)),
                SessionErrorCode.RECORDING_CONSENT_REQUIRED);
    }

    @Test
    void recordedSessionAcceptsConsent() throws Exception {
        long session = startRecordedSession();
        request(member, session, "{\"deviceId\":\"%s\",\"recordingConsent\":true}".formatted(UUID.randomUUID()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("READY"));
    }

    @Test
    void bannedMemberIsRejected() throws Exception {
        long session = startSession(study);
        db.update("insert into session_entry_bans(session_id, user_id) values (?,?)", session, member);
        rejects(request(member, session, deviceOnly(UUID.randomUUID())), SessionErrorCode.ENTRY_BANNED);
    }

    @Test
    void fullRoomIsRejected() throws Exception {
        long session = startSession(study);
        reserve(leader, session);
        for (int i = 0; i < 5; i++) {
            reserve(addMember(), session);
        }
        rejects(request(member, session, deviceOnly(UUID.randomUUID())), SessionErrorCode.ROOM_FULL);
    }

    @Test
    void confirmingAnExpiredReservationIsRejected() throws Exception {
        long session = startSession(study);
        reserve(member, session);
        db.update("update session_entry_seats set expires_at=utc_timestamp(6) - interval 1 minute where session_id=? and user_id=?",
                session, member);
        rejects(request(member, session, """
                {"deviceId":"%s","confirmedReservationId":"%s"}
                """.formatted(UUID.randomUUID(), reservationOf(session, member))), SessionErrorCode.RESERVATION_EXPIRED);
    }

    @Test
    void anonymousRequestIsUnauthorized() throws Exception {
        long session = startSession(study);
        send(session, deviceOnly(UUID.randomUUID()), csrf()).andExpect(status().isUnauthorized());
    }

    @Test
    void requestWithoutCsrfTokenIsForbidden() throws Exception {
        long session = startSession(study);
        send(session, deviceOnly(UUID.randomUUID()), login(member)).andExpect(status().isForbidden());
    }

    @Test
    void guestAccountIsForbidden() throws Exception {
        long session = startSession(study);
        send(session, deviceOnly(UUID.randomUUID()), user("guest").roles("GUEST"), csrf())
                .andExpect(status().isForbidden());
    }

    @Nested
    @TestPropertySource(properties = "app.livekit.api-secret=")
    class WithoutApiSecret {
        @Test
        void entryIsUnavailableAndLeavesNoReservationOrDisconnectTask() throws Exception {
            long session = startSession(study);
            rejects(request(member, session, deviceOnly(UUID.randomUUID())), SessionErrorCode.LIVE_UNAVAILABLE)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SES_ERR-018"))
                    .andExpect(jsonPath("$.message").value("화상 입장을 준비 중입니다."));
            assertThat(occupiedSeats(session)).isZero();
            assertThat(db.queryForObject("select count(*) from live_disconnect_tasks where session_id=?",
                    Integer.class, session)).isZero();
        }

        @Test
        void retryFromTheSameDeviceKeepsTheExistingReservation() throws Exception {
            long session = startSession(study);
            var device = UUID.randomUUID();
            liveEntry.join(member, study, session, false, device, null);
            var original = seatOf(session, member);

            rejects(request(member, session, deviceOnly(device)), SessionErrorCode.LIVE_UNAVAILABLE);
            assertThat(seatOf(session, member)).isEqualTo(original);
        }

        @Test
        void confirmedSwitchKeepsTheOriginalReservationAndDevice() throws Exception {
            long session = startSession(study);
            reserve(member, session);
            var original = seatOf(session, member);

            rejects(request(member, session, """
                    {"deviceId":"%s","confirmedReservationId":"%s"}
                    """.formatted(UUID.randomUUID(), original.get("reservation_id"))), SessionErrorCode.LIVE_UNAVAILABLE);
            assertThat(seatOf(session, member)).isEqualTo(original);
        }

        @Test
        void leavingFreesTheSeatWithoutSettings() throws Exception {
            long session = startSession(study);
            reserve(member, session);

            mvc.perform(post("/api/studies/{study}/sessions/{session}/live/leave", study, session)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reservationId\":\"%s\"}".formatted(reservationOf(session, member)))
                            .with(login(member)).with(csrf()))
                    .andExpect(status().isOk());

            assertThat(occupiedSeats(session)).isZero();
        }

        @Test
        void nonMemberIsRejectedBeforeSettingsAreChecked() throws Exception {
            long session = startSession(study);
            rejects(request(register(), session, deviceOnly(UUID.randomUUID())), StudyErrorCode.STUDY_NOT_FOUND);
        }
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

    private long createStudy() {
        return studies.create(leader, new StudyCreateIn("스터디", "학습", null, Map.of())).id();
    }

    private long createSession(long studyId) {
        return sessions.create(leader, studyId, UUID.randomUUID(),
                new SessionCreateIn("회차", "목표", null, null, null, null)).id();
    }

    private long startSession(long studyId) {
        long session = createSession(studyId);
        sessions.start(leader, studyId, session);
        return session;
    }

    private long startRecordedSession() {
        long session = createSession(study);
        sessions.edit(leader, study, session, new SessionPlanUpdateIn(0L, "회차", "목표", null, null,
                RecordingMode.AUDIO, List.of()));
        sessions.start(leader, study, session);
        return session;
    }

    private void reserve(long userId, long session) {
        liveEntry.join(userId, study, session, false, UUID.randomUUID(), null);
    }

    private String reservationOf(long session, long userId) {
        return db.queryForObject("select reservation_id from session_entry_seats where session_id=? and user_id=?",
                String.class, session, userId);
    }

    private Map<String, Object> seatOf(long session, long userId) {
        return db.queryForMap("""
                select seat_no, device_id, reservation_id, expires_at from session_entry_seats
                where session_id=? and user_id=?
                """, session, userId);
    }

    private int occupiedSeats(long session) {
        return db.queryForObject("select count(*) from session_entry_seats where session_id=? and user_id is not null",
                Integer.class, session);
    }

    private static String deviceOnly(UUID device) {
        return "{\"deviceId\":\"%s\"}".formatted(device);
    }

    private static RequestPostProcessor login(long userId) {
        return user(new LoginUserDetails(new LoginAccount(userId, "member@example.test", null, "USER", true)));
    }

    private ResultActions request(long userId, long session, String body) throws Exception {
        return send(session, body, login(userId), csrf());
    }

    private ResultActions send(long session, String body, RequestPostProcessor... processors) throws Exception {
        var request = post("/api/studies/{study}/sessions/{session}/live/join", study, session)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        for (var processor : processors) {
            request.with(processor);
        }
        return mvc.perform(request);
    }

    private static ResultActions rejects(ResultActions result, ErrorCode code) throws Exception {
        return result.andExpect(status().is(code.getHttpStatus().value()))
                .andExpect(jsonPath("$.code").value(code.getCode()))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    private Map<String, Object> data(ResultActions result) throws Exception {
        return data(result.andReturn().getResponse().getContentAsString());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(String response) {
        return (Map<String, Object>) json.readValue(response, Map.class).get("data");
    }
}
