package com.covia.api.studysession.service;

import com.covia.api.global.error.BizException;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.studysession.LiveWebhook;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.StudySessionRepository;
import io.livekit.server.AccessToken;
import io.livekit.server.RoomJoin;
import io.livekit.server.RoomName;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.CannotAcquireLockException;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class LiveEventServiceTest {
    private static final String URL = "wss://live.example.test";
    private static final String KEY = "test-only-api-key";
    private static final String SECRET = "test-only-api-secret-that-is-not-used-anywhere-else";
    private static final long USER = 11;
    private static final long STUDY = 22;
    private static final long SESSION = 33;
    private static final UUID RESERVATION = UUID.randomUUID();
    private static final String SID = "PA_CYMyxsdk7oaa";
    private static final long JOINED_AT_MS = 1_797_987_854_195L;

    private final SessionLiveEntryService seats = mock(SessionLiveEntryService.class);
    private final StudySessionRepository sessions = mock(StudySessionRepository.class);
    private final LiveRoomClient rooms = mock(LiveRoomClient.class);
    private final LiveEventService service = new LiveEventService(seats, sessions, rooms, URL, KEY, SECRET);

    @BeforeEach
    void sessionBelongsToTheStudy() {
        when(sessions.findStudyId(SESSION)).thenReturn(Optional.of(STUDY));
    }

    @Test
    void joiningWithTheCurrentReservationConfirmsTheSeat() throws Exception {
        when(seats.confirmReservation(USER, STUDY, SESSION, RESERVATION, JOINED_AT_MS)).thenReturn(true);

        receive(joined(RESERVATION.toString()));

        verify(seats).confirmReservation(USER, STUDY, SESSION, RESERVATION, JOINED_AT_MS);
        verifyNoInteractions(rooms);
    }

    @Test
    void joiningWithAReservationThatIsNoLongerCurrentIsDisconnected() throws Exception {
        when(seats.confirmReservation(USER, STUDY, SESSION, RESERVATION, JOINED_AT_MS)).thenReturn(false);

        receive(joined(RESERVATION.toString()));

        verify(rooms).disconnect(SESSION, USER, SID);
    }

    static List<ErrorCode> ineligible() {
        return List.of(StudyErrorCode.STUDY_NOT_FOUND, SessionErrorCode.ENTRY_BANNED);
    }

    @ParameterizedTest
    @MethodSource("ineligible")
    void joiningWithoutEligibilityIsDisconnected(ErrorCode reason) throws Exception {
        when(seats.confirmReservation(USER, STUDY, SESSION, RESERVATION, JOINED_AT_MS)).thenThrow(new BizException(reason));

        receive(joined(RESERVATION.toString()));

        verify(rooms).disconnect(SESSION, USER, SID);
    }

    @Test
    void joiningARoomWithoutASessionIsDisconnected() throws Exception {
        when(sessions.findStudyId(SESSION)).thenReturn(Optional.empty());

        receive(joined(RESERVATION.toString()));

        verify(rooms).disconnect(SESSION, USER, SID);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "R5")
    void joiningWithoutAReservationIdIsDisconnected(String metadata) throws Exception {
        receive(joined(metadata));

        verify(rooms).disconnect(SESSION, USER, SID);
    }

    static List<RuntimeException> serverErrors() {
        return List.of(new CannotAcquireLockException("잠금 대기 시간 초과"), new IllegalArgumentException("내부 오류"));
    }

    @ParameterizedTest
    @MethodSource("serverErrors")
    void serverErrorWhileConfirmingIsReportedWithoutDisconnecting(RuntimeException error) {
        when(seats.confirmReservation(USER, STUDY, SESSION, RESERVATION, JOINED_AT_MS)).thenThrow(error);

        assertServerError(() -> receive(joined(RESERVATION.toString())));
        verifyNoInteractions(rooms);
    }

    @Test
    void serverErrorWhileFindingTheSessionIsReportedWithoutDisconnecting() {
        when(sessions.findStudyId(SESSION)).thenThrow(new CannotAcquireLockException("DB 오류"));

        assertServerError(() -> receive(joined(RESERVATION.toString())));
        verifyNoInteractions(rooms);
    }

    @Test
    void failureToDisconnectIsReported() {
        doThrow(new IllegalStateException("LiveKit 요청 실패")).when(rooms).disconnect(SESSION, USER, SID);

        assertServerError(() -> receive(joined(RESERVATION.toString())));
    }

    static Stream<Arguments> endings() {
        return Stream.of("participant_left", "participant_connection_aborted").flatMap(event -> Stream.concat(
                Stream.of("PARTICIPANT_REMOVED", "ROOM_DELETED", "ROOM_CLOSED")
                        .map(reason -> Arguments.of(event, reason, true)),
                Stream.of("CLIENT_INITIATED", "DUPLICATE_IDENTITY", "CONNECTION_TIMEOUT", "UNKNOWN_REASON", null,
                                "REASON_UNKNOWN_TO_THE_SDK")
                        .map(reason -> Arguments.of(event, reason, false))));
    }

    @ParameterizedTest
    @MethodSource("endings")
    void onlyAnEndByTheServerReleasesTheSeatAndAnyOtherEndHoldsIt(String event, String reason, boolean released)
            throws Exception {
        receive(event(event, "session-" + SESSION, "member-" + USER, RESERVATION.toString(), reason));

        if (released) {
            verify(seats).releaseReservation(USER, SESSION, RESERVATION, JOINED_AT_MS);
        } else {
            verify(seats).holdReservation(USER, SESSION, RESERVATION, JOINED_AT_MS);
        }
        verifyNoMoreInteractions(seats);
        verifyNoInteractions(rooms);
    }

    @ParameterizedTest
    @CsvSource(value = {"null,PARTICIPANT_REMOVED", "R5,PARTICIPANT_REMOVED", "R5,CONNECTION_TIMEOUT"}, nullValues = "null")
    void leavingWithoutAReservationIdChangesNoSeat(String metadata, String reason) throws Exception {
        receive(event("participant_left", "session-" + SESSION, "member-" + USER, metadata, reason));

        verifyNoInteractions(seats, rooms);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PARTICIPANT_REMOVED", "CONNECTION_TIMEOUT"})
    void serverErrorWhileLeavingIsReported(String reason) {
        var error = new CannotAcquireLockException("DB 오류");
        when(seats.releaseReservation(anyLong(), anyLong(), any(), anyLong())).thenThrow(error);
        when(seats.holdReservation(anyLong(), anyLong(), any(), anyLong())).thenThrow(error);

        assertServerError(() -> receive(event("participant_left", "session-" + SESSION, "member-" + USER,
                RESERVATION.toString(), reason)));
    }

    @ParameterizedTest
    @CsvSource({
            "lobby,member-11", "session-,member-11", "session-33a,member-11", "session-99999999999999999999,member-11",
            "session-33,guest-11", "session-33,member-", "session-33,member-11a", "session-33,member-99999999999999999999"
    })
    void eventsOfOtherRoomsAndIdentitiesAreIgnored(String room, String identity) throws Exception {
        receive(event("participant_joined", room, identity, RESERVATION.toString(), null));
        receive(event("participant_left", room, identity, RESERVATION.toString(), "PARTICIPANT_REMOVED"));

        verifyNoInteractions(seats, sessions, rooms);
    }

    @Test
    void otherEventsAreIgnored() throws Exception {
        receive(event("track_published", "session-" + SESSION, "member-" + USER, RESERVATION.toString(), null));
        receive("{\"event\":\"room_started\",\"room\":{\"name\":\"session-" + SESSION + "\"}}");

        verifyNoInteractions(seats, sessions, rooms);
    }

    @ParameterizedTest
    @CsvSource({
            "''," + KEY + "," + SECRET, URL + ",''," + SECRET, URL + "," + KEY + ",''",
            "' '," + KEY + "," + SECRET, URL + ",' '," + SECRET, URL + "," + KEY + ",' '"
    })
    void anyMissingSettingMakesEventsUnavailable(String url, String key, String secret) throws Exception {
        var unconfigured = new LiveEventService(seats, sessions, rooms, url, key, secret);
        var body = joined(RESERVATION.toString());
        var authorization = LiveWebhook.sign(body, KEY, SECRET, Instant.now().plusSeconds(300));

        assertRejected(() -> unconfigured.handle(authorization, body), SessionErrorCode.LIVE_UNAVAILABLE);
    }

    static Stream<Arguments> invalidAuthorizations() throws Exception {
        var body = joined(RESERVATION.toString());
        var valid = Instant.now().plusSeconds(300);
        var participantToken = new AccessToken(KEY, SECRET);
        participantToken.setIdentity("member-" + USER);
        participantToken.setMetadata(RESERVATION.toString());
        participantToken.setExpiration(Date.from(valid));
        participantToken.addGrants(new RoomJoin(true), new RoomName("session-" + SESSION));
        return Stream.of(
                Arguments.of("서명 없음", null),
                Arguments.of("빈 서명", ""),
                Arguments.of("JWT가 아님", "not-a-jwt"),
                Arguments.of("다른 시크릿", LiveWebhook.sign(body, KEY, SECRET + "-other", valid)),
                Arguments.of("다른 키", LiveWebhook.sign(body, "other-key", SECRET, valid)),
                Arguments.of("만료", LiveWebhook.sign(body, KEY, SECRET, Instant.now().minusSeconds(600))),
                Arguments.of("바뀐 본문", LiveWebhook.sign(joined(UUID.randomUUID().toString()), KEY, SECRET, valid)),
                Arguments.of("참가 토큰", participantToken.toJwt()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidAuthorizations")
    void anythingButLiveKitsSignatureOfThisBodyIsRejected(String description, String authorization) {
        assertRejected(() -> service.handle(authorization, joined(RESERVATION.toString())),
                SessionErrorCode.INVALID_LIVE_SIGNATURE);
    }

    /** 서명은 발급 시각부터 유효하다. LiveKit 서버의 시계가 조금 빨라도 알림을 받아야 한다. */
    @Test
    void eventFromAServerWithASlightlyFastClockIsAccepted() throws Exception {
        when(seats.confirmReservation(USER, STUDY, SESSION, RESERVATION, JOINED_AT_MS)).thenReturn(true);
        var body = joined(RESERVATION.toString());

        service.handle(LiveWebhook.sign(body, KEY, SECRET, Instant.now().plusSeconds(330)), body);

        verify(seats).confirmReservation(USER, STUDY, SESSION, RESERVATION, JOINED_AT_MS);
    }

    @Test
    void signedBodyThatCannotBeParsedIsRejected() {
        assertRejected(() -> receive("{\"event\":"), SessionErrorCode.INVALID_LIVE_SIGNATURE);
    }

    private void receive(String body) throws Exception {
        service.handle(LiveWebhook.sign(body, KEY, SECRET, Instant.now().plusSeconds(300)), body);
    }

    private static String joined(String metadata) {
        return event("participant_joined", "session-" + SESSION, "member-" + USER, metadata, null);
    }

    private static String event(String event, String room, String identity, String metadata, String reason) {
        return LiveWebhook.participantEvent(event, room, identity, SID, JOINED_AT_MS, metadata, reason);
    }

    private void assertRejected(ThrowingCallable request, SessionErrorCode code) {
        assertThatThrownBy(request).isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(code));
        verifyNoInteractions(seats, sessions, rooms);
    }

    /** 업무 거절이 아닌 서버 오류여야 LiveKit이 같은 알림을 다시 보낸다. */
    private static void assertServerError(ThrowingCallable request) {
        assertThatThrownBy(request).satisfies(error -> {
            if (error instanceof BizException rejection) {
                assertThat(rejection.getErrorCode().getHttpStatus().is5xxServerError()).isTrue();
            }
        });
    }
}
