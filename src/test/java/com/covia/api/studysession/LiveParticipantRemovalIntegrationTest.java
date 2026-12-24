package com.covia.api.studysession;

import com.covia.api.global.error.CommonErrorCode;
import com.covia.api.global.error.ErrorCode;
import com.covia.api.study.dto.StudyPermissionsUpdateIn;
import com.covia.api.study.enums.PermissionScope;
import com.covia.api.study.enums.StudyAction;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.service.StudyInviteService;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.LiveFixture.Disconnect;
import com.covia.api.studysession.LiveFixture.Exit;
import com.covia.api.studysession.dto.DiscussionTextIn;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.service.DiscussionService;
import com.covia.api.studysession.service.LiveDisconnectService;
import com.covia.api.studysession.service.LiveEventService;
import com.covia.api.studysession.service.LiveRoomClient;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.covia.api.studysession.LiveApi.accepts;
import static com.covia.api.studysession.LiveApi.fails;
import static com.covia.api.studysession.LiveApi.login;
import static com.covia.api.studysession.LiveApi.rejects;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 화상 강퇴의 권한과 거절, 강퇴 뒤의 입장과 연결, 다른 요청과의 경합.
 * 강퇴 기록이 있을 때의 입장·웹훅·보정 규칙 자체는 각 기능의 테스트에 있다. 예약 실행은 멈추고 끊기 작업을 직접 처리한다.
 */
@SpringBootTest(properties = {
        "app.study-session.start-enabled=true",
        "app.study.lifecycle-enabled=true",
        "app.livekit.url=" + LiveJoinApiIntegrationTest.URL,
        "app.livekit.api-key=" + LiveWebhookApiIntegrationTest.KEY,
        "app.livekit.api-secret=" + LiveWebhookApiIntegrationTest.SECRET
})
@MockitoBean(types = TaskScheduler.class)
class LiveParticipantRemovalIntegrationTest {
    private static final long UNKNOWN = Long.MAX_VALUE;

    @Autowired JdbcTemplate db;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired DiscussionService discussion;
    @Autowired StudyInviteService invites;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired LiveEventService events;
    @Autowired LiveDisconnectService disconnects;
    @Autowired WebApplicationContext web;
    @MockitoSpyBean LiveDisconnectTasks tasks;
    @MockitoBean LiveRoomClient rooms;
    private MockMvc mvc;
    private LiveFixture fixture;
    private LockOverlap overlap;
    private long leader;
    private long member;
    private long operator;
    private long study;
    private long session;

    private enum Outcome {
        OK(null),
        DENIED(SessionErrorCode.DENIED),
        TARGET_IS_LEADER(StudyErrorCode.LEADER_CANNOT_BE_REMOVED);

        private final ErrorCode error;

        Outcome(ErrorCode error) {
            this.error = error;
        }
    }

    /** 강퇴와 겹칠 수 있는 대상의 화상 요청. */
    private enum LiveRequest { ENTER, SWITCH_DEVICE, CONFIRM, LEAVE }

    @BeforeEach
    void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        fixture = new LiveFixture(web);
        overlap = new LockOverlap(web);
        leader = fixture.leader;
        study = fixture.createStudy();
        member = fixture.addMember(study);
        // 회원 ID는 스터디장 < 대상 < 운영자 순이다.
        operator = addOperator(study);
        delegate(study, PermissionScope.LEADER_AND_OPERATORS);
        session = fixture.startSession(study);
        when(rooms.isConfigured()).thenReturn(true);
    }

    @AfterEach
    void clean() {
        fixture.clean();
    }

    @ParameterizedTest(name = "{0}, {1}")
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            요청자,   권한 범위,            자신,             스터디장,         다른 운영자, 다른 스터디원
            LEADER,   LEADER_ONLY,          TARGET_IS_LEADER, TARGET_IS_LEADER, OK,          OK
            LEADER,   LEADER_AND_OPERATORS, TARGET_IS_LEADER, TARGET_IS_LEADER, OK,          OK
            OPERATOR, LEADER_ONLY,          DENIED,           DENIED,           DENIED,      DENIED
            OPERATOR, LEADER_AND_OPERATORS, DENIED,           TARGET_IS_LEADER, DENIED,      OK
            MEMBER,   LEADER_ONLY,          DENIED,           DENIED,           DENIED,      DENIED
            MEMBER,   LEADER_AND_OPERATORS, DENIED,           DENIED,           DENIED,      DENIED
            """)
    void roleAndDelegatedScopeDecideWhoCanBeRemoved(StudyRole callerRole, PermissionScope scope, Outcome self,
            Outcome toLeader, Outcome toOperator, Outcome toMember) throws Exception {
        delegate(study, scope);
        long caller = switch (callerRole) {
            case LEADER -> leader;
            case OPERATOR -> operator;
            case MEMBER -> member;
        };
        long otherOperator = addOperator(study);
        long otherMember = fixture.addMember(study);
        for (long participant : List.of(leader, operator, member, otherOperator, otherMember)) {
            fixture.reserve(participant, study, session);
        }

        assertRemoval(caller, caller, self);
        assertRemoval(caller, leader, toLeader);
        assertRemoval(caller, otherOperator, toOperator);
        assertRemoval(caller, otherMember, toMember);
    }

    @Test
    void studyRemovalAndVideoRemovalAreDelegatedSeparately() throws Exception {
        long another = fixture.addMember(study);

        delegate(study, StudyAction.REMOVE_STUDY_MEMBER);
        rejects(remove(operator, member), SessionErrorCode.DENIED);
        accepts(removeFromStudy(operator, another));

        delegate(study, StudyAction.REMOVE_VIDEO_PARTICIPANT);
        rejects(removeFromStudy(operator, member), StudyErrorCode.REMOVAL_DENIED);
        accepts(remove(operator, member));
        assertThat(studies.detail(member, study).myRole()).isEqualTo(StudyRole.MEMBER);
    }

    /** 권한이 있는 운영자라도 지금 그 스터디의 활성 멤버가 아니면 스터디가 있는지도 알 수 없다. */
    @ParameterizedTest
    @ValueSource(strings = {"참여한 적 없음", "LEFT", "REMOVED", "SUSPENDED", "삭제된 스터디", "없는 스터디"})
    void callerWithoutActiveMembershipFindsNoStudy(String state) throws Exception {
        fixture.reserve(member, study, session);
        long caller = operator;
        long requested = study;
        switch (state) {
            case "참여한 적 없음" -> caller = fixture.register();
            case "LEFT", "REMOVED" -> setMembership(operator, state);
            case "SUSPENDED" -> setAccount(operator, state);
            case "삭제된 스터디" -> db.update("update studies set deleted_at=now() where id=?", study);
            case "없는 스터디" -> requested = UNKNOWN;
            default -> throw new IllegalArgumentException(state);
        }

        assertRejected(caller, requested, session, member, StudyErrorCode.STUDY_NOT_FOUND);
    }

    @ParameterizedTest
    @ValueSource(strings = {"참여한 적 없음", "LEFT", "REMOVED", "다른 스터디 멤버", "SUSPENDED", "DORMANT", "WITHDRAWN", "없는 회원"})
    void onlyAnActiveMemberOfTheStudyCanBeRemoved(String state) throws Exception {
        fixture.reserve(member, study, session);
        long target = member;
        switch (state) {
            case "참여한 적 없음" -> target = fixture.register();
            case "LEFT", "REMOVED" -> setMembership(member, state);
            case "다른 스터디 멤버" -> target = fixture.addMember(fixture.createStudy());
            case "SUSPENDED", "DORMANT", "WITHDRAWN" -> setAccount(member, state);
            case "없는 회원" -> target = UNKNOWN;
            default -> throw new IllegalArgumentException(state);
        }

        assertRejected(leader, study, session, target, StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND);
    }

    @Test
    void onlyASessionInProgressOfTheStudyAcceptsRemovals() throws Exception {
        long otherStudy = fixture.createStudy();
        fixture.addToStudy(otherStudy, member);
        long otherSession = fixture.startSession(otherStudy);
        fixture.reserve(member, otherStudy, otherSession);
        long preparing = fixture.createSession(study);
        sessions.end(leader, study, session);

        assertRejected(leader, study, UNKNOWN, member, SessionErrorCode.MISSING);
        assertRejected(leader, study, otherSession, member, SessionErrorCode.MISSING);
        assertRejected(leader, study, preparing, member, SessionErrorCode.PHASE);
        assertRejected(leader, study, session, member, SessionErrorCode.PHASE);
    }

    /**
     * 요청자의 멤버십, 스터디 종료, 요청자의 권한, 대상의 멤버십, 대상의 역할, 회차의 소속, 회차의 상태 순서다.
     * 각 요청은 확인하려는 이유와 그 뒤의 이유에 모두 해당한다.
     */
    @Test
    void rejectsByCallerThenTargetThenSession() throws Exception {
        long outsider = fixture.register();
        long otherOperator = addOperator(study);
        long otherStudy = fixture.createStudy();
        long endedElsewhere = fixture.startSession(otherStudy);
        sessions.end(leader, otherStudy, endedElsewhere);
        sessions.end(leader, study, session);

        for (long target : List.of(UNKNOWN, leader, otherOperator, member)) {
            for (long requested : List.of(UNKNOWN, endedElsewhere, session)) {
                assertRejected(member, study, requested, target, SessionErrorCode.DENIED);
            }
        }
        for (long requested : List.of(UNKNOWN, session)) {
            assertRejected(leader, study, requested, UNKNOWN, StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND);
            assertRejected(leader, study, requested, leader, StudyErrorCode.LEADER_CANNOT_BE_REMOVED);
            assertRejected(operator, study, requested, leader, StudyErrorCode.LEADER_CANNOT_BE_REMOVED);
            assertRejected(operator, study, requested, otherOperator, SessionErrorCode.DENIED);
            assertRejected(operator, study, requested, operator, SessionErrorCode.DENIED);
        }
        assertRejected(leader, study, endedElsewhere, member, SessionErrorCode.MISSING);

        studies.close(leader, study, 0);
        assertRejected(outsider, study, UNKNOWN, UNKNOWN, StudyErrorCode.STUDY_NOT_FOUND);
        for (long caller : List.of(member, leader)) {
            assertRejected(caller, study, UNKNOWN, UNKNOWN, StudyErrorCode.STUDY_CLOSED);
            assertRejected(caller, study, session, member, StudyErrorCode.STUDY_CLOSED);
        }
    }

    @Test
    void removalRequiresAMemberLoginAndACsrfToken() throws Exception {
        fixture.reserve(member, study, session);
        var before = snapshot();

        mvc.perform(request(study, session, member).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(request(study, session, member).with(login(leader))).andExpect(status().isForbidden());
        mvc.perform(request(study, session, member).with(user("guest").roles("GUEST")).with(csrf()))
                .andExpect(status().isForbidden());
        assertThat(snapshot()).isEqualTo(before);

        accepts(remove(leader, member));
    }

    @Test
    void liveKitIdentityAndReservationIdAreNotAcceptedAsTheTarget() throws Exception {
        var reservation = fixture.reserve(member, study, session);
        var before = snapshot();

        for (Object target : List.of("member-" + member + "-" + reservation, reservation)) {
            rejects(mvc.perform(request(study, session, target).with(login(leader)).with(csrf())), CommonErrorCode.INVALID_INPUT);
        }

        assertThat(snapshot()).isEqualTo(before);
    }

    /** 입장한 적이 없거나 잠깐 연결이 끊긴 사이에도 강퇴할 수 있고, 어느 경우에도 자리가 남지 않는다. 비운 예약은 작업에 남긴다. */
    @ParameterizedTest
    @ValueSource(strings = {"입장한 적 없음", "예약함", "접속함", "연결이 끊겨 맡아 둠", "예약이 만료됨", "화상에서 나감"})
    void memberCanBeRemovedWhateverTheirSeat(String state) throws Exception {
        UUID freed = null;
        if (!state.equals("입장한 적 없음")) {
            var reservation = fixture.reserve(member, study, session);
            long joinedAtMs = LiveFixture.nextJoinedAtMs();
            freed = reservation;
            switch (state) {
                case "예약함" -> { }
                case "접속함" -> confirm(reservation, joinedAtMs);
                case "연결이 끊겨 맡아 둠" -> {
                    confirm(reservation, joinedAtMs);
                    assertThat(liveEntry.holdReservation(member, session, reservation, joinedAtMs)).isTrue();
                }
                case "예약이 만료됨" -> fixture.expireAfterSeconds(session, member, -60);
                case "화상에서 나감" -> {
                    liveEntry.leave(member, study, session, reservation);
                    freed = null;
                }
                default -> throw new IllegalArgumentException(state);
            }
        }
        fixture.clearTasks(session);

        accepts(remove(leader, member));

        assertThat(bannedIn(session)).containsExactly(member);
        assertThat(fixture.seatedIn(session)).isEmpty();
        assertThat(fixture.disconnectsOf(session)).containsExactly(new Disconnect(member, freed));
        fails(() -> fixture.reserve(member, study, session), SessionErrorCode.ENTRY_BANNED);
    }

    @Test
    void neitherAnotherDeviceNorConsentNorAConfirmedSwitchLetsTheRemovedMemberBackIn() throws Exception {
        long recordedStudy = fixture.createStudy();
        fixture.addToStudy(recordedStudy, member);
        long recorded = fixture.startRecordedSession(recordedStudy);
        var device = UUID.randomUUID();
        var sameDevice = "{\"deviceId\":\"%s\",\"recordingConsent\":true}".formatted(device);
        join(recordedStudy, recorded, sameDevice).andExpect(status().isOk());
        var reservation = db.queryForObject("select reservation_id from session_entry_seats where session_id=? and user_id=?",
                String.class, recorded, member);

        accepts(remove(leader, recordedStudy, recorded, member));

        for (var body : List.of(sameDevice,
                "{\"deviceId\":\"%s\",\"recordingConsent\":true}".formatted(UUID.randomUUID()),
                "{\"deviceId\":\"%s\",\"recordingConsent\":true,\"confirmedReservationId\":\"%s\"}"
                        .formatted(UUID.randomUUID(), reservation))) {
            rejects(join(recordedStudy, recorded, body), SessionErrorCode.ENTRY_BANNED);
        }
        assertThat(fixture.seatedIn(recorded)).isEmpty();
    }

    /**
     * 강퇴할 때 대상이 방에 없으면 LiveKit의 참가자 목록에도 없다. 그래도 입장할 때 받았거나 접속 중에 갱신된 토큰으로 다시
     * 접속할 수 있으므로, 강퇴 전에 이미 자리에서 빠진 예약까지 모두 내보내기를 요청한다.
     */
    @ParameterizedTest
    @ValueSource(strings = {"토큰만 받음", "접속했다가 끊김", "화상에서 나감", "만료된 자리를 다른 회원이 가져감"})
    void reservationOfTheRemovedMemberIsRevokedEvenIfTheyAreNotConnected(String state) throws Exception {
        var reservation = fixture.reserve(member, study, session);
        switch (state) {
            case "토큰만 받음" -> { }
            case "접속했다가 끊김" -> {
                long joinedAtMs = LiveFixture.nextJoinedAtMs();
                confirm(reservation, joinedAtMs);
                assertThat(liveEntry.holdReservation(member, session, reservation, joinedAtMs)).isTrue();
            }
            case "화상에서 나감" -> liveEntry.leave(member, study, session, reservation);
            case "만료된 자리를 다른 회원이 가져감" -> {
                fixture.expireAfterSeconds(session, member, -60);
                fixture.reserve(operator, study, session);
                assertThat(fixture.seatedIn(session)).containsExactly(operator);
            }
            default -> throw new IllegalArgumentException(state);
        }
        accepts(remove(leader, member));
        when(rooms.listConnections(session)).thenReturn(List.of());

        disconnects.processDue();

        verify(rooms).remove(session, new LiveRoomClient.Connection(member, reservation));
        verify(rooms).remove(eq(session), any());
        assertThat(fixture.tasksOf(session)).isEmpty();
    }

    /** 강퇴 전에 발급한 예약의 참가 알림이 뒤늦게 와도 자리를 주지 않고 내보낸다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void reservationReceivedBeforeTheRemovalIsNeverConfirmed(boolean connectedBefore) throws Exception {
        var reservation = fixture.reserve(member, study, session);
        if (connectedBefore) {
            confirm(reservation, LiveFixture.nextJoinedAtMs());
        }
        accepts(remove(leader, member));
        long next = fixture.addMember(study);
        fixture.reserve(next, study, session);

        var joined = LiveWebhook.participantEvent("participant_joined", "session-" + session,
                "member-" + member + "-" + reservation, "PA_late", LiveFixture.nextJoinedAtMs(), null);
        events.handle(LiveWebhook.sign(joined, LiveWebhookApiIntegrationTest.KEY, LiveWebhookApiIntegrationTest.SECRET,
                Instant.now().plusSeconds(300)), joined);

        verify(rooms).disconnect(session, new LiveRoomClient.Connection(member, reservation), "PA_late");
        assertThat(fixture.seatedIn(session)).containsExactly(next);
    }

    @Test
    void freedSeatCanBeTakenAtOnce() throws Exception {
        fixture.reserve(member, study, session);
        for (int i = 0; i < 5; i++) {
            fixture.reserve(fixture.addMember(study), study, session);
        }
        fails(() -> fixture.reserve(operator, study, session), SessionErrorCode.ROOM_FULL);

        accepts(remove(leader, member));
        fixture.reserve(operator, study, session);

        assertThat(fixture.seatedIn(session)).hasSize(6).contains(operator).doesNotContain(member);
    }

    @Test
    void repeatedRemovalSucceedsAndKeepsTheFirstRecord() throws Exception {
        var before = databaseTime();
        accepts(remove(operator, member));
        assertThat((LocalDateTime) bans(session).getFirst().get("banned_at")).isBetween(before, databaseTime());
        db.update("update session_entry_bans set banned_at='2026-01-02 03:04:05.678901' where session_id=?", session);
        var first = bans(session);

        accepts(remove(operator, member));
        accepts(remove(leader, member));

        assertThat(bans(session)).hasSize(1).isEqualTo(first);
    }

    /** 스터디 나가기·강퇴와 같은 조건이다. LiveKit 설정이 없고 비운 자리도 없을 때만 작업을 남기지 않는다. */
    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            LiveKit 설정, 자리,  작업 수
            true,         true,  1
            true,         false, 1
            false,        true,  1
            false,        false, 0
            """)
    void disconnectIsRequestedIfASeatWasFreedOrLiveKitIsConfigured(boolean configured, boolean seated, int expected)
            throws Exception {
        when(rooms.isConfigured()).thenReturn(configured);
        long otherStudy = fixture.createStudy();
        fixture.addToStudy(otherStudy, member);
        long otherSession = fixture.startSession(otherStudy);
        fixture.reserve(member, otherStudy, otherSession);
        if (seated) {
            fixture.reserve(member, study, session);
        }
        fixture.clearTasks(session);
        fixture.clearTasks(otherSession);

        accepts(remove(leader, member));

        assertThat(fixture.tasksOf(session)).hasSize(expected).allMatch(target -> target == member);
        assertThat(bannedIn(session)).containsExactly(member);
        assertThat(fixture.tasksOf(otherSession)).as("다른 스터디").isEmpty();
        assertThat(fixture.seatedIn(otherSession)).as("다른 스터디").containsExactly(member);
        assertThat(bannedIn(otherSession)).as("다른 스터디").isEmpty();
    }

    /** 참가 알림을 놓치면 한 회원의 연결이 여럿일 수 있다. 요청 중에는 LiveKit을 부르지 않는다. */
    @Test
    void processingTheRequestedDisconnectRemovesEveryConnectionOfTheTargetOnly() throws Exception {
        var current = new LiveRoomClient.Connection(member, fixture.reserve(member, study, session));
        var missed = new LiveRoomClient.Connection(member, UUID.randomUUID());
        var other = new LiveRoomClient.Connection(leader, fixture.reserve(leader, study, session));
        fixture.clearTasks(session);

        accepts(remove(leader, member));
        verify(rooms, atLeast(0)).isConfigured();
        verifyNoMoreInteractions(rooms);

        when(rooms.listConnections(session)).thenReturn(List.of(missed, other, current));
        disconnects.processDue();

        verify(rooms).remove(session, current);
        verify(rooms).remove(session, missed);
        verify(rooms, never()).remove(session, other);
        assertThat(fixture.tasksOf(session)).isEmpty();
        assertThat(fixture.seatedIn(session)).containsExactly(leader);
    }

    /** 기록만 남거나 자리만 비면 안 된다. */
    @Test
    void failureWhileRequestingTheDisconnectRestoresEverything() throws Exception {
        fixture.reserve(member, study, session);
        fixture.clearTasks(session);
        var before = snapshot();
        doThrow(new DataAccessResourceFailureException("작업 저장 실패")).when(tasks)
                .enqueueMember(eq(session), eq(member), any());

        rejects(remove(leader, member), CommonErrorCode.INTERNAL_ERROR);

        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void removedMemberLosesOnlyTheLiveRoomOfThatSession() throws Exception {
        var participating = studies.detail(member, study);
        fixture.reserve(member, study, session);

        accepts(remove(leader, member));

        assertThat(studies.detail(member, study)).isEqualTo(participating);
        String path = "/api/studies/" + study;
        for (String url : List.of(path, path + "/members", path + "/sessions", path + "/sessions/" + session)) {
            mvc.perform(get(url).with(login(member))).andExpect(status().isOk());
        }
        sessions.end(member, study, session);
        discussion.ask(member, study, session, new DiscussionTextIn("질문"));
        long question = sessions.detail(member, study, session).questions().getFirst().id();
        discussion.answer(member, study, session, question, new DiscussionTextIn("답변"));
        assertThat(sessions.detail(leader, study, session).questions()).singleElement().satisfies(saved -> {
            assertThat(saved.authorId()).isEqualTo(member);
            assertThat(saved.answers()).singleElement().satisfies(answer -> assertThat(answer.authorId()).isEqualTo(member));
        });

        long next = fixture.startSession(study);
        fixture.reserve(member, study, next);
        assertThat(fixture.seatedIn(next)).containsExactly(member);
        assertThat(bannedIn(next)).isEmpty();
        assertThat(bannedIn(session)).as("끝난 회차의 기록").containsExactly(member);
    }

    /** 운영자가 스터디원을 화상에서 강퇴한 뒤에 일어나는 일. */
    @ParameterizedTest
    @ValueSource(strings = {"대상이 운영자가 됨", "대상이 스터디장이 됨", "대상이 나갔다가 재참여", "대상이 스터디 강퇴에서 풀려 재참여",
            "강퇴 권한 회수", "요청자의 운영자 해제", "요청자가 스터디를 나감"})
    void laterMembershipAndPermissionChangesKeepTheRecord(String change) throws Exception {
        accepts(remove(operator, member));
        var recorded = bans(session);

        switch (change) {
            case "대상이 운영자가 됨" -> fixture.promote(member, study, StudyRole.OPERATOR);
            case "대상이 스터디장이 됨" -> fixture.promote(member, study, StudyRole.LEADER);
            case "대상이 나갔다가 재참여" -> {
                studies.leave(member, study);
                invites.join(member, fixture.issueCode(study));
            }
            case "대상이 스터디 강퇴에서 풀려 재참여" -> {
                studies.removeMember(leader, study, member);
                studies.releaseRemovedMember(leader, study, member);
                invites.join(member, fixture.issueCode(study));
            }
            case "강퇴 권한 회수" -> delegate(study, PermissionScope.LEADER_ONLY);
            case "요청자의 운영자 해제" -> studies.updateMemberRole(leader, study, operator, StudyRole.MEMBER);
            case "요청자가 스터디를 나감" -> studies.leave(operator, study);
            default -> throw new IllegalArgumentException(change);
        }

        fails(() -> fixture.reserve(member, study, session), SessionErrorCode.ENTRY_BANNED);
        assertThat(bans(session)).isEqualTo(recorded);
    }

    @ParameterizedTest
    @EnumSource
    void liveRequestQueuedBehindRemovalSeesTheRecord(LiveRequest request) throws Exception {
        var reservation = request == LiveRequest.ENTER ? null : fixture.reserve(member, study, session);

        overlap.run(() -> accepts(remove(leader, member)), () -> {
            if (request == LiveRequest.LEAVE) {
                send(request, reservation);
            } else {
                fails(() -> send(request, reservation), SessionErrorCode.ENTRY_BANNED);
            }
        });

        assertBannedWithoutASeat();
    }

    @ParameterizedTest
    @EnumSource
    void removalQueuedBehindALiveRequestLeavesNoSeat(LiveRequest request) throws Exception {
        var reservation = request == LiveRequest.ENTER ? null : fixture.reserve(member, study, session);

        overlap.run(() -> send(request, reservation), () -> accepts(remove(leader, member)));

        assertBannedWithoutASeat();
    }

    @Test
    void sessionEndQueuedBehindRemovalKeepsTheRecord() throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> accepts(remove(leader, member)), () -> sessions.end(operator, study, session));

        assertBannedWithoutASeat();
    }

    @Test
    void removalQueuedBehindSessionEndLeavesNoRecord() throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> sessions.end(operator, study, session),
                () -> rejects(remove(leader, member), SessionErrorCode.PHASE));

        assertThat(bannedIn(session)).isEmpty();
    }

    /** 화상 강퇴는 역할을 바꾸지 않으므로 뒤에 처리된 지정·승계도 성공한다. */
    @ParameterizedTest
    @EnumSource(value = StudyRole.class, names = {"OPERATOR", "LEADER"})
    void promotionQueuedBehindRemovalSucceedsAndKeepsTheRecord(StudyRole promoted) throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> accepts(remove(operator, member)), () -> fixture.promote(member, study, promoted));

        assertThat(studies.detail(member, study).myRole()).isEqualTo(promoted);
        assertBannedWithoutASeat();
    }

    /** 운영자가 스터디원의 강퇴를 요청한 사이 대상이 운영자나 스터디장이 되었다. */
    @ParameterizedTest
    @CsvSource({"OPERATOR, DENIED", "LEADER, TARGET_IS_LEADER"})
    void removalQueuedBehindAPromotionChecksTheNewRole(StudyRole promoted, Outcome expected) throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> fixture.promote(member, study, promoted),
                () -> rejects(remove(operator, member), expected.error));

        assertThat(bannedIn(session)).isEmpty();
        assertThat(fixture.seatedIn(session)).containsExactly(member);
    }

    @ParameterizedTest
    @ValueSource(strings = {"운영자 해제", "권한 회수", "스터디장 승계"})
    void removalQueuedBehindTheCallersLossOfAuthorityIsDenied(String change) throws Exception {
        fixture.reserve(member, study, session);
        long caller = change.equals("스터디장 승계") ? leader : operator;

        overlap.run(() -> {
            switch (change) {
                case "운영자 해제" -> studies.updateMemberRole(leader, study, operator, StudyRole.MEMBER);
                case "권한 회수" -> delegate(study, PermissionScope.LEADER_ONLY);
                case "스터디장 승계" -> fixture.promote(operator, study, StudyRole.LEADER);
                default -> throw new IllegalArgumentException(change);
            }
        }, () -> rejects(remove(caller, member), SessionErrorCode.DENIED));

        assertThat(bannedIn(session)).isEmpty();
        assertThat(fixture.seatedIn(session)).containsExactly(member);
    }

    @ParameterizedTest
    @EnumSource
    void exitQueuedBehindRemovalSucceedsAndKeepsTheRecord(Exit exit) throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> accepts(remove(leader, member)), () -> fixture.exit(member, study, exit));

        assertThat(membershipStatus()).isEqualTo("LEFT");
        assertBannedWithoutASeat();
    }

    @ParameterizedTest
    @EnumSource
    void removalQueuedBehindExitFindsNoActiveMember(Exit exit) throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> fixture.exit(member, study, exit),
                () -> rejects(remove(leader, member), StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND));

        assertThat(bannedIn(session)).isEmpty();
        assertThat(fixture.seatedIn(session)).isEmpty();
    }

    @Test
    void simultaneousRemovalsOfTheSameMemberBothSucceedWithTheFirstRecord() throws Exception {
        fixture.reserve(member, study, session);
        var first = new AtomicReference<List<Map<String, Object>>>();

        overlap.run(() -> accepts(remove(leader, member)), () -> accepts(remove(operator, member)),
                () -> first.set(bans(session)));

        assertBannedWithoutASeat();
        assertThat(bans(session)).isEqualTo(first.get());
    }

    /** 기록이 없는지 읽은 뒤 넣으면 읽을 때 생긴 간격 잠금이 다른 스터디의 강퇴를 막고, 서로 막으면 교착된다. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void removalDoesNotWaitForAnUnfinishedRemovalInAnotherStudy(boolean seated) throws Exception {
        long otherStudy = fixture.createStudy();
        long otherMember = fixture.addMember(otherStudy);
        long otherOperator = addOperator(otherStudy);
        delegate(otherStudy, PermissionScope.LEADER_AND_OPERATORS);
        long otherSession = fixture.startSession(otherStudy);
        if (seated) {
            fixture.reserve(member, study, session);
            fixture.reserve(otherMember, otherStudy, otherSession);
        }

        overlap.runWithoutWaiting(() -> accepts(remove(operator, member)),
                () -> accepts(remove(otherOperator, otherStudy, otherSession, otherMember)));

        assertThat(bannedIn(session)).containsExactly(member);
        assertThat(bannedIn(otherSession)).containsExactly(otherMember);
    }

    /**
     * 입장은 강퇴 기록이 없는지 읽은 뒤 자리를 잠근다. 강퇴가 자리부터 잠그고 기록을 넣으면, 다른 스터디의 첫 입장과도
     * 간격 잠금으로 교착된다.
     */
    @Test
    void removalWaitingForAnEntryInAnotherStudyDoesNotBlockItsSeat() throws Exception {
        long otherStudy = fixture.createStudy();
        long otherMember = fixture.addMember(otherStudy);
        long otherSession = fixture.startSession(otherStudy);

        overlap.run(() -> db.queryForList("select user_id from session_entry_bans where session_id=? and user_id=? for share",
                        otherSession, otherMember),
                () -> accepts(remove(leader, member)),
                () -> fixture.reserve(otherMember, otherStudy, otherSession));

        assertThat(bannedIn(session)).containsExactly(member);
        assertThat(fixture.seatedIn(otherSession)).containsExactly(otherMember);
    }

    /** 앞 순서의 행을 기다리는 동안 뒤 순서의 행을 잠그고 있으면 다른 요청과 교착될 수 있다. */
    @Test
    void removalLocksAccountsByIdThenStudyThenMembershipThenSessionThenSeats() throws Exception {
        assertThat(member).isBetween(leader, operator);

        for (long caller : List.of(leader, operator)) {
            var rows = List.of(
                    "select id from users where id=" + Math.min(caller, member),
                    "select id from users where id=" + Math.max(caller, member),
                    "select id from studies where id=" + study,
                    "select id from study_members where study_id=" + study,
                    "select id from study_sessions where id=" + session,
                    "select seat_no from session_entry_seats where session_id=" + session);
            for (int held = 0; held < rows.size() - 1; held++) {
                var blocking = rows.get(held);
                var later = rows.subList(held + 1, rows.size());
                // 앞의 강퇴가 비운 자리를 다시 채워, 사용 중인 자리만 먼저 잠그는 경우도 찾는다.
                db.update("delete from session_entry_bans where session_id=?", session);
                fixture.reserve(member, study, session);
                overlap.run(() -> db.queryForList(blocking + " for update"), () -> accepts(remove(caller, member)),
                        () -> later.forEach(row -> assertThatCode(() -> db.queryForList(row + " for update nowait"))
                                .as("[%s]를 기다리는 동안 [%s]", blocking, row).doesNotThrowAnyException()));
            }
        }
    }

    private long addOperator(long studyId) {
        long id = fixture.addMember(studyId);
        fixture.promote(id, studyId, StudyRole.OPERATOR);
        return id;
    }

    private void delegate(long studyId, PermissionScope scope) {
        studies.updatePermissions(leader, studyId, new StudyPermissionsUpdateIn(
                Map.of(StudyAction.REMOVE_VIDEO_PARTICIPANT, scope)));
    }

    /** 두 강퇴 권한 중 하나만 운영자에게 위임한다. */
    private void delegate(long studyId, StudyAction delegated) {
        var other = delegated == StudyAction.REMOVE_STUDY_MEMBER
                ? StudyAction.REMOVE_VIDEO_PARTICIPANT : StudyAction.REMOVE_STUDY_MEMBER;
        studies.updatePermissions(leader, studyId, new StudyPermissionsUpdateIn(
                Map.of(delegated, PermissionScope.LEADER_AND_OPERATORS, other, PermissionScope.LEADER_ONLY)));
    }

    private void setMembership(long userId, String state) {
        db.update("update study_members set member_status=?,left_at='2026-02-01' where study_id=? and user_id=?",
                state, study, userId);
    }

    private void setAccount(long userId, String state) {
        db.update("update users set status=? where id=?", state, userId);
    }

    private void confirm(UUID reservation, long joinedAtMs) {
        assertThat(liveEntry.confirmReservation(member, study, session, reservation, joinedAtMs)).isTrue();
    }

    private void send(LiveRequest request, UUID reservation) {
        switch (request) {
            case ENTER -> fixture.reserve(member, study, session);
            case SWITCH_DEVICE -> liveEntry.join(member, study, session, false, UUID.randomUUID(), reservation);
            case CONFIRM -> confirm(reservation, LiveFixture.nextJoinedAtMs());
            case LEAVE -> liveEntry.leave(member, study, session, reservation);
        }
    }

    private static MockHttpServletRequestBuilder request(long studyId, long sessionId, Object target) {
        return delete("/api/studies/{study}/sessions/{session}/live/participants/{target}", studyId, sessionId, target);
    }

    private ResultActions remove(long caller, long studyId, long sessionId, long target) throws Exception {
        return mvc.perform(request(studyId, sessionId, target).with(login(caller)).with(csrf()));
    }

    /** 준비한 스터디의 진행 중 회차에서 강퇴한다. */
    private ResultActions remove(long caller, long target) throws Exception {
        return remove(caller, study, session, target);
    }

    private ResultActions removeFromStudy(long caller, long target) throws Exception {
        return mvc.perform(delete("/api/studies/{study}/members/{target}", study, target).with(login(caller)).with(csrf()));
    }

    private ResultActions join(long studyId, long sessionId, String body) throws Exception {
        return mvc.perform(post("/api/studies/{study}/sessions/{session}/live/join", studyId, sessionId)
                .contentType(MediaType.APPLICATION_JSON).content(body).with(login(member)).with(csrf()));
    }

    /** 성공하면 대상의 기록과 끊기 작업이 하나씩 늘고 대상의 자리만 빈다. 멤버십과 회차는 그대로다. */
    private void assertRemoval(long caller, long target, Outcome expected) throws Exception {
        if (expected != Outcome.OK) {
            assertRejected(caller, study, session, target, expected.error);
            return;
        }
        var before = snapshot();
        var banned = new ArrayList<>(bannedIn(session));
        var seated = new ArrayList<>(fixture.seatedIn(session));
        var requested = new ArrayList<>(fixture.tasksOf(session));

        accepts(remove(caller, target));

        banned.add(target);
        assertThat(seated.remove(target)).as("강퇴 전에 자리가 있었다").isTrue();
        requested.add(target);
        assertThat(bannedIn(session)).containsExactlyInAnyOrderElementsOf(banned);
        assertThat(fixture.seatedIn(session)).isEqualTo(seated);
        assertThat(fixture.tasksOf(session)).isEqualTo(requested);
        assertThat(snapshot()).containsEntry("study_members", before.get("study_members"))
                .containsEntry("study_sessions", before.get("study_sessions"));
    }

    private void assertRejected(long caller, long studyId, long sessionId, long target, ErrorCode expected) throws Exception {
        var before = snapshot();

        rejects(remove(caller, studyId, sessionId, target), expected);

        assertThat(snapshot()).isEqualTo(before);
    }

    /** 강퇴가 바꿀 수 있는 모든 행. 준비한 스터디는 모두 스터디장이 만들었다. */
    private Map<String, List<Map<String, Object>>> snapshot() {
        var rows = new LinkedHashMap<String, List<Map<String, Object>>>();
        rows.put("study_members", db.queryForList("""
                select m.* from study_members m join studies s on s.id=m.study_id
                where s.created_by_user_id=? order by m.id
                """, leader));
        rows.put("study_sessions", db.queryForList("""
                select x.* from study_sessions x join studies s on s.id=x.study_id
                where s.created_by_user_id=? order by x.id
                """, leader));
        for (var table : List.of("session_entry_bans", "session_entry_seats", "live_disconnect_tasks")) {
            rows.put(table, db.queryForList("""
                    select t.* from %s t join study_sessions x on x.id=t.session_id join studies s on s.id=x.study_id
                    where s.created_by_user_id=? order by 1,2
                    """.formatted(table), leader));
        }
        return rows;
    }

    private List<Map<String, Object>> bans(long sessionId) {
        return db.queryForList("select * from session_entry_bans where session_id=? order by user_id", sessionId);
    }

    private List<Long> bannedIn(long sessionId) {
        return bans(sessionId).stream().map(ban -> (Long) ban.get("user_id")).toList();
    }

    private String membershipStatus() {
        return db.queryForObject("select member_status from study_members where study_id=? and user_id=?",
                String.class, study, member);
    }

    private LocalDateTime databaseTime() {
        return db.queryForObject("select current_timestamp(6)", LocalDateTime.class);
    }

    private void assertBannedWithoutASeat() {
        assertThat(bannedIn(session)).containsExactly(member);
        assertThat(fixture.seatedIn(session)).isEmpty();
    }
}
