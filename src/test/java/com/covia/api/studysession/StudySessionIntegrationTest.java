package com.covia.api.studysession;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.error.BizException;
import com.covia.api.study.dto.*;
import com.covia.api.study.enums.*;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.AnswerUpdateIn;
import com.covia.api.studysession.dto.CommonTaskCheckIn;
import com.covia.api.studysession.dto.CommonTaskCreateIn;
import com.covia.api.studysession.dto.CommonTaskUpdateIn;
import com.covia.api.studysession.dto.DiscussionTextIn;
import com.covia.api.studysession.dto.MaterialLinkCreateIn;
import com.covia.api.studysession.dto.PersonalTaskCreateIn;
import com.covia.api.studysession.dto.PersonalTaskUpdateIn;
import com.covia.api.studysession.dto.QuestionUpdateIn;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionDetailOut;
import com.covia.api.studysession.dto.SessionHeaderOut;
import com.covia.api.studysession.dto.SessionPlanUpdateIn;
import com.covia.api.studysession.dto.SessionPresentation;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.enums.CheckPolicy;
import com.covia.api.studysession.enums.QuestionState;
import com.covia.api.studysession.enums.RecordingMode;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.MaterialBucket;
import com.covia.api.studysession.service.ClamScanner;
import com.covia.api.studysession.service.DiscussionService;
import com.covia.api.studysession.service.MaterialFileService;
import com.covia.api.studysession.service.MaterialService;
import com.covia.api.studysession.service.PreparationService;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;

import static com.covia.api.study.enums.StudyAction.*;
import static com.covia.api.studysession.enums.SessionStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"app.study-session.start-enabled=true","app.study.lifecycle-enabled=true"})
class StudySessionIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired SessionLiveEntryService liveEntry;
    @Autowired TransactionTemplate transactions;
    @MockitoSpyBean StudyRepository studyRows;
    @Autowired PreparationService prep;
    @Autowired DiscussionService discussion;
    @Autowired MaterialService materials;
    @Autowired MaterialFileService files;
    @Autowired UserRegistration registration;
    @Autowired WebApplicationContext web;
    @MockitoBean MaterialBucket bucket;
    @MockitoBean ClamScanner scanner;
    private MockMvc mvc;
    private long leader, member, outsider, study;
    private final List<Long> extraMembers = new ArrayList<>();
    private static final long JOINED_AT_MS = 1_797_987_854_195L;
    private static final SessionCreateIn EMPTY = new SessionCreateIn("첫 회차","목표",null,null,null,null);

    @BeforeEach void fixture() {
        mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        leader = register("장"); member = register("멤버"); outsider = register("외부");
        study = studies.create(leader, new StudyCreateIn("스터디","학습",null,Map.of())).id();
        db.update("insert into study_members(study_id,user_id) values (?,?)",study,member);
    }
    private long register(String name) { return registration.registerEmail(UUID.randomUUID()+"@example.test","{noop}fixture",name); }
    private long create() { return sessions.create(member,study,UUID.randomUUID(),EMPTY).id(); }
    private long addMember() {
        long id = register("참가자");
        extraMembers.add(id);
        db.update("insert into study_members(study_id,user_id) values (?,?)", study, id);
        return id;
    }

    private SessionSeatDecision.Reserved reserve(long userId, long session, UUID device) {
        return (SessionSeatDecision.Reserved) liveEntry.join(userId, study, session, false, device, null);
    }
    private SessionDetailOut detail(long id) { return sessions.detail(member,study,id); }
    private void restrict(StudyAction action) {
        studies.updatePermissions(leader, study, new StudyPermissionsUpdateIn(Map.of(action, PermissionScope.LEADER_ONLY)));
    }
    private static void fails(Runnable operation, com.covia.api.global.error.ErrorCode code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(code));
    }
    @AfterEach void clean() {
        var published = db.queryForList("""
                select m.object_key from session_materials m join study_sessions s on s.id=m.session_id
                where s.study_id=? and m.object_key is not null
                """, String.class, study);
        db.update("delete from studies where created_by_user_id=?",leader);
        for (var key : published) db.update("delete from session_file_objects where object_key=? and material_id is null",key);
        var accounts = new ArrayList<>(List.of(leader, member, outsider));
        accounts.addAll(extraMembers);
        for (long id : accounts) {
            db.update("delete from auth_identities where user_id=?",id);
            db.update("delete from users where id=?",id);
        }
    }

    @Test void creationIsAtomicNumberedAndRetryable() {
        var key = UUID.randomUUID();
        var in = new SessionCreateIn("제목","목표",null,null,List.of(new CommonTaskCreateIn("공통",null)),List.of(new PersonalTaskCreateIn(leader,"배정")));
        var first = sessions.create(member, study, key, in);
        assertThat(sessions.create(member, study, key, in)).isEqualTo(first);
        fails(()->sessions.create(member,study,key,EMPTY),SessionErrorCode.REQUEST_REUSED);
        assertThat(detail(first.id()).personalTasks()).singleElement().satisfies(t -> {
            assertThat(t.ownerId()).isEqualTo(leader); assertThat(t.createdBy()).isEqualTo(member);
        });
        restrict(SET_COMMON_TASK);
        fails(()->sessions.create(member,study,UUID.randomUUID(),in),SessionErrorCode.DENIED);
        assertThat(sessions.list(member,study)).hasSize(1);
        create();
        assertThat(sessions.list(member,study)).extracting(SessionHeaderOut::sessionNo).containsExactly(1,2);
        fails(()->sessions.list(outsider,study),StudyErrorCode.STUDY_NOT_FOUND);
    }

    @Test void policyAndScopeAreRecheckedForEachRequest() throws Exception {
        long id = create();
        String path="/api/studies/"+study+"/sessions/"+id;
        var who = user(new LoginUserDetails(new LoginAccount(member,"test@example.test",null,"USER",true)));
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).with(user("guest").roles("GUEST"))).andExpect(status().isForbidden());
        mvc.perform(post(path+"/start").with(who)).andExpect(status().isForbidden());
        restrict(START_SESSION);
        mvc.perform(post(path+"/start").with(who).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(path).with(who)).andExpect(status().isOk()).andExpect(jsonPath("$.data.session.title").value("첫 회차"));
        long anotherStudy = studies.create(leader,new StudyCreateIn("다른 스터디","별도 목표",null,null)).id();
        fails(()->sessions.detail(leader,anotherStudy,id),SessionErrorCode.MISSING);
        studies.leave(member,study);
        mvc.perform(get(path).with(who)).andExpect(status().isNotFound());
    }

    @Test void editingCommonPreparationRequiresExplicitCheckPolicyAndPreservesOwnership() {
        long s=create();
        prep.addCommon(member,study,s,new CommonTaskCreateIn("읽기","읽기"));
        var task=detail(s).commonTasks().getFirst();
        prep.check(member,study,s,task.id(),new CommonTaskCheckIn(true,0L));
        prep.check(leader,study,s,task.id(),new CommonTaskCheckIn(true,0L));
        fails(()->prep.editCommon(leader,study,s,task.id(),new CommonTaskUpdateIn(0L,"바꿈",null,null)),SessionErrorCode.CHECK_CHOICE);
        prep.editCommon(member,study,s,task.id(),new CommonTaskUpdateIn(0L,"유지",null,CheckPolicy.KEEP));
        assertThat(detail(s).commonTasks().getFirst().checkedBy()).containsExactlyInAnyOrder(member,leader);
        prep.editCommon(leader,study,s,task.id(),new CommonTaskUpdateIn(1L,"해제",null,CheckPolicy.RESET));
        fails(()->prep.check(member,study,s,task.id(),new CommonTaskCheckIn(true,1L)),SessionErrorCode.STALE);
        assertThat(detail(s).commonTasks().getFirst().checkedBy()).isEmpty();
        restrict(ASSIGN_PERSONAL_TASK);
        fails(()->prep.addPersonal(member,study,s,new PersonalTaskCreateIn(leader,"타인")),SessionErrorCode.DENIED);
        prep.addPersonal(member,study,s,new PersonalTaskCreateIn(null,"자기 준비"));
        prep.addPersonal(leader,study,s,new PersonalTaskCreateIn(member,"배정"));
        var personal=detail(s).personalTasks().getLast();
        fails(()->prep.removePersonal(leader,study,s,personal.id(),0),SessionErrorCode.DENIED);
        prep.editPersonal(member,study,s,personal.id(),new PersonalTaskUpdateIn(0L,"수정"));
        fails(()->prep.editPersonal(member,study,s,personal.id(),new PersonalTaskUpdateIn(0L,"오래된 화면")),SessionErrorCode.STALE);
        prep.removePersonal(member,study,s,personal.id(),1);
    }

    @Test void questionsRetainEndSnapshotAndAuthorRights() {
        long s=create();
        sessions.edit(member,study,s,new SessionPlanUpdateIn(0L,"회차","목표",null,null,RecordingMode.AUDIO,
                List.of(new SessionPresentation(member,"발표 B"),new SessionPresentation(leader,"발표 A"))));
        assertThat(detail(s).presentations()).extracting(SessionPresentation::presenterId).containsExactly(member,leader);
        discussion.ask(member,study,s,new DiscussionTextIn("처음 질문"));
        long q=detail(s).questions().getFirst().id();
        discussion.answer(leader,study,s,q,new DiscussionTextIn("당시 답변"));
        long a=detail(s).questions().getFirst().answers().getFirst().id();
        fails(()->discussion.removeAnswer(member,study,s,q,a,0),SessionErrorCode.DENIED);
        fails(()->discussion.update(leader,study,s,q,new QuestionUpdateIn(0L,"처음 질문",QuestionState.RESOLVED,null)),SessionErrorCode.DENIED);
        sessions.start(member,study,s);
        fails(()->discussion.answer(member,study,s,q,new DiscussionTextIn("화상 전")),SessionErrorCode.PHASE);
        fails(()->prep.addPersonal(member,study,s,new PersonalTaskCreateIn(null,"진행 중")),SessionErrorCode.PHASE);
        fails(()->studies.close(leader,study,0),SessionErrorCode.ALREADY_LIVE);
        restrict(END_SESSION);
        fails(()->sessions.end(member,study,s),SessionErrorCode.DENIED);
        var end=sessions.end(leader,study,s);
        discussion.update(member,study,s,q,new QuestionUpdateIn(0L,"지금 질문",QuestionState.RESOLVED,"선택적 요약"));
        discussion.editAnswer(leader,study,s,q,a,new AnswerUpdateIn(0L,"현재 답변"));
        assertThat(sessions.end(leader,study,s).endedAt()).isEqualTo(end.endedAt());
        assertThat(db.queryForObject("select ended_questions from study_sessions where id=?",String.class,s))
                .contains("당시 답변","처음 질문","PENDING").doesNotContain("지금 질문","현재 답변");
        fails(()->sessions.start(leader,study,s),SessionErrorCode.PHASE);
        studies.close(leader,study,0);
        assertThat(detail(s).questions().getFirst().state()).isEqualTo(QuestionState.RESOLVED);
        fails(()->discussion.ask(member,study,s,new DiscussionTextIn("닫힘")),StudyErrorCode.STUDY_CLOSED);
    }

    @Test void concurrentStartsAndClosureHaveOneWinner() throws Exception {
        long a=create(), b=create();
        var results=race(()->sessions.start(member,study,a),()->sessions.start(leader,study,b));
        assertThat(results).containsExactlyInAnyOrder("OK",SessionErrorCode.ALREADY_LIVE.getCode());
        var live=sessions.list(leader,study).getFirst();
        assertThat(live.status()).isEqualTo(IN_PROGRESS);
        sessions.end(leader,study,live.id());
        var next=live.id()==a ? b : a;
        results=race(()->sessions.start(member,study,next),()->studies.close(leader,study,0));
        assertThat(results).contains("OK");
        assertThat(results).containsAnyOf(SessionErrorCode.ALREADY_LIVE.getCode(),StudyErrorCode.STUDY_CLOSED.getCode());
        assertThat(studies.detail(member,study).closedAt()!=null && detail(next).session().status()==IN_PROGRESS).isFalse();
    }

    @Test void concurrentCreatesUseDifferentNumbersAndRetriesShareASession() throws Exception {
        UUID key=UUID.randomUUID();
        assertThat(race(()->sessions.create(member,study,key,EMPTY),()->sessions.create(member,study,key,EMPTY))).containsOnly("OK");
        assertThat(race(this::create,()->sessions.create(leader,study,UUID.randomUUID(),EMPTY))).containsOnly("OK");
        assertThat(sessions.list(member,study)).extracting(SessionHeaderOut::sessionNo).containsExactly(1,2,3);
    }

    @Test
    void savingPresentationsDoesNotBlockAnotherStudy() {
        long first = create();
        long otherStudy = studies.create(leader, new StudyCreateIn("다른 스터디", "연습", null, Map.of())).id();
        long second = sessions.create(leader, otherStudy, UUID.randomUUID(), EMPTY).id();
        try (var worker = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(status -> {
                sessions.edit(member, study, first, new SessionPlanUpdateIn(0L, "회차", "목표", null, null,
                        RecordingMode.OFF, List.of()));
                // 첫 트랜잭션이 끝나기 전에 다른 스터디의 저장이 끝나야 한다. 빈 구간까지 잠그면 서로 기다린다.
                CompletableFuture.runAsync(() -> sessions.edit(leader, otherStudy, second,
                        new SessionPlanUpdateIn(0L, "회차", "목표", null, null, RecordingMode.OFF,
                                List.of(new SessionPresentation(leader, "첫 발표")))), worker)
                        .orTimeout(10, TimeUnit.SECONDS).join();
            });
        }
        assertThat(sessions.detail(leader, otherStudy, second).presentations()).hasSize(1);
    }

    @Test
    void editingReplacesAllSavedPresentations() {
        long session = create();
        var first = new SessionPresentation(member, "첫 발표");
        var second = new SessionPresentation(leader, "둘째 발표");
        long version = 0;
        for (var presentations : List.of(List.of(first, second), List.of(second), List.<SessionPresentation>of())) {
            sessions.edit(member, study, session, new SessionPlanUpdateIn(version++, "회차", "목표", null, null,
                    RecordingMode.OFF, presentations));
            assertThat(detail(session).presentations()).isEqualTo(presentations);
        }
    }

    @Test
    void aMemberWhoLeftCannotConfirmTheirReservation() {
        long session = create();
        sessions.start(leader, study, session);
        var reserved = reserve(member, session, UUID.randomUUID());
        studies.leave(member, study);

        fails(() -> liveEntry.confirmReservation(member, study, session, reserved.reservationId(), JOINED_AT_MS), StudyErrorCode.STUDY_NOT_FOUND);
        assertThat(db.queryForObject("select count(*) from session_entry_seats where session_id=? and user_id is not null",
                Integer.class, session)).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = RecordingMode.class, names = {"AUDIO", "AUDIO_VIDEO"})
    void recordedSessionsRequireConsent(RecordingMode recording) {
        long session = create();
        sessions.edit(leader, study, session, new SessionPlanUpdateIn(0L, "회차", "목표", null, null, recording, List.of()));
        sessions.start(leader, study, session);
        var device = UUID.randomUUID();
        fails(() -> liveEntry.join(member, study, session, false, device, null), SessionErrorCode.RECORDING_CONSENT_REQUIRED);
        assertThat(liveEntry.join(member, study, session, true, device, null)).isInstanceOf(SessionSeatDecision.Reserved.class);
    }

    @Test
    void lastSeatGoesToOnlyOneMemberAndAFullRoomStillAllowsItsOwnDeviceToSwitch() throws Exception {
        long session = create();
        sessions.start(leader, study, session);
        var device = UUID.randomUUID();
        var original = reserve(member, session, device);
        for (int i = 0; i < 4; i++) {
            reserve(addMember(), session, UUID.randomUUID());
        }
        long first = addMember();
        long second = addMember();
        var results = race(() -> reserve(first, session, UUID.randomUUID()),
                () -> reserve(second, session, UUID.randomUUID()));
        assertThat(results).containsExactlyInAnyOrder("OK", SessionErrorCode.ROOM_FULL.getCode());
        assertThat(reserve(member, session, device)).isEqualTo(original);

        var newDevice = UUID.randomUUID();
        assertThat(liveEntry.join(member, study, session, false, newDevice, null))
                .isEqualTo(new SessionSeatDecision.SwitchRequired(original.reservationId()));
        var replacement = (SessionSeatDecision.Reserved) liveEntry.join(
                member, study, session, false, newDevice, original.reservationId());
        assertThat(replacement.reservationId()).isNotEqualTo(original.reservationId());
        assertThat(db.queryForObject("""
                select count(*) from session_entry_seats where session_id=? and user_id is not null
                """, Integer.class, session)).isEqualTo(6);

        assertThat(liveEntry.releaseReservation(member, session, replacement.reservationId(), JOINED_AT_MS)).isTrue();
        reserve(results.getFirst().equals("OK") ? second : first, session, UUID.randomUUID());
    }

    @Test
    void concurrentSameDeviceRetriesReturnTheSameReservation() throws Exception {
        long session = create();
        sessions.start(leader, study, session);
        var device = UUID.randomUUID();
        var reservations = new ConcurrentLinkedQueue<SessionSeatDecision.Reserved>();
        Runnable request = () -> reservations.add(reserve(member, session, device));
        assertThat(race(request, request)).containsOnly("OK");
        assertThat(reservations).hasSize(2).containsOnly(reservations.element());
    }

    @Test
    void firstReservationsInDifferentStudiesAreIndependent() throws Exception {
        long secondStudy = studies.create(leader, new StudyCreateIn("다른 스터디", "연습", null, Map.of())).id();
        long first = create();
        long second = sessions.create(leader, secondStudy, UUID.randomUUID(), EMPTY).id();
        sessions.start(leader, study, first);
        sessions.start(leader, secondStudy, second);
        var device = UUID.randomUUID();
        assertThat(race(() -> reserve(member, first, device),
                () -> liveEntry.join(leader, secondStudy, second, false, device, null))).containsOnly("OK");
        assertThat(liveEntry.join(leader, study, first, false, UUID.randomUUID(), null))
                .isInstanceOf(SessionSeatDecision.Reserved.class);
    }

    @Test
    void ineligibleRequestsDoNotReserveASeat() {
        long session = create();
        sessions.edit(leader, study, session, new SessionPlanUpdateIn(0L, "회차", "목표", null, null,
                RecordingMode.AUDIO, List.of()));
        var device = UUID.randomUUID();
        fails(() -> liveEntry.join(member, study, session, true, device, null), SessionErrorCode.PHASE);
        sessions.start(leader, study, session);
        fails(() -> liveEntry.join(outsider, study, session, true, device, null), StudyErrorCode.STUDY_NOT_FOUND);
        fails(() -> liveEntry.join(member, study, session, false, device, null), SessionErrorCode.RECORDING_CONSENT_REQUIRED);
        db.update("insert into session_entry_bans(session_id, user_id) values (?,?)", session, member);
        fails(() -> liveEntry.join(member, study, session, true, device, null), SessionErrorCode.ENTRY_BANNED);
        assertThat(db.queryForObject("select count(*) from session_entry_seats where session_id=?", Integer.class, session)).isZero();
    }

    @Test
    void anEarlierTransactionSnapshotCannotReviveAnEndedRoom() {
        long session = create();
        sessions.start(leader, study, session);
        try (var worker = Executors.newSingleThreadExecutor()) {
            fails(() -> transactions.executeWithoutResult(status -> {
                assertThat(detail(session).session().status()).isEqualTo(IN_PROGRESS);
                CompletableFuture.runAsync(() -> sessions.end(leader, study, session), worker)
                        .orTimeout(10, TimeUnit.SECONDS).join();
                reserve(member, session, UUID.randomUUID());
            }), SessionErrorCode.PHASE);
        }
        assertThat(db.queryForObject("select count(*) from session_entry_seats where session_id=?", Integer.class, session)).isZero();
    }

    @Test
    void onlyTheConfirmedReservationCanBeReplacedAndLateEventsCannotReleaseItsSuccessor() {
        long session = create();
        sessions.start(leader, study, session);
        var originalDevice = UUID.randomUUID();
        var original = reserve(member, session, originalDevice);
        assertThat(liveEntry.confirmReservation(leader, study, session, original.reservationId(), JOINED_AT_MS)).isFalse();
        assertThat(reserve(member, session, originalDevice)).isEqualTo(original);
        assertThat(liveEntry.confirmReservation(member, study, session, original.reservationId(), JOINED_AT_MS)).isTrue();
        assertThat(liveEntry.confirmReservation(member, study, session, original.reservationId(), JOINED_AT_MS)).isTrue();
        assertThat(liveEntry.confirmReservation(leader, study, session, original.reservationId(), JOINED_AT_MS)).isFalse();
        assertThat(liveEntry.join(member, study, session, false, originalDevice, null))
                .isEqualTo(new SessionSeatDecision.Connected(original.reservationId()));

        var nextDevice = UUID.randomUUID();
        var challenge = (SessionSeatDecision.SwitchRequired) liveEntry.join(member, study, session, false, nextDevice, null);
        var next = (SessionSeatDecision.Reserved) liveEntry.join(member, study, session, false, nextDevice, challenge.currentReservationId());
        assertThat(liveEntry.join(member, study, session, false, nextDevice, challenge.currentReservationId())).isEqualTo(next);
        assertThat(liveEntry.join(member, study, session, false, UUID.randomUUID(), original.reservationId()))
                .isEqualTo(new SessionSeatDecision.SwitchRequired(next.reservationId()));
        assertThat(liveEntry.confirmReservation(member, study, session, original.reservationId(), JOINED_AT_MS)).isFalse();
        assertThat(liveEntry.releaseReservation(member, session, original.reservationId(), JOINED_AT_MS)).isFalse();
        assertThat(liveEntry.releaseReservation(leader, session, next.reservationId(), JOINED_AT_MS)).isFalse();
        assertThat(reserve(member, session, nextDevice)).isEqualTo(next);
        assertThat(liveEntry.releaseReservation(member, session, next.reservationId(), JOINED_AT_MS)).isTrue();
        assertThat(liveEntry.releaseReservation(member, session, next.reservationId(), JOINED_AT_MS)).isFalse();
        fails(() -> liveEntry.join(member, study, session, false, UUID.randomUUID(), next.reservationId()),
                SessionErrorCode.RESERVATION_EXPIRED);
    }

    @Test
    void anExpiredPendingSeatCanBeReusedAndEndingTheSessionReleasesAllSeats() {
        long session = create();
        sessions.start(leader, study, session);
        var pending = reserve(member, session, UUID.randomUUID());
        assertThat(db.queryForObject("""
                select timestampdiff(second, utc_timestamp(6), expires_at) from session_entry_seats
                where session_id=? and user_id=?
                """, Integer.class, session, member)).isBetween(110, 120);
        for (int i = 0; i < 5; i++) {
            var user = addMember();
            var reserved = reserve(user, session, UUID.randomUUID());
            assertThat(liveEntry.confirmReservation(user, study, session, reserved.reservationId(), JOINED_AT_MS)).isTrue();
        }
        long waiting = addMember();
        fails(() -> reserve(waiting, session, UUID.randomUUID()), SessionErrorCode.ROOM_FULL);
        db.update("update session_entry_seats set expires_at=utc_timestamp(6) where session_id=? and user_id=?",
                session, member);
        // 이 서버와 DB의 시계가 달라도 만료된 뒤가 되도록 저장된 만료 시각을 기준으로 한다.
        long joinedAfterExpiry = db.queryForObject("select expires_at from session_entry_seats where session_id=? and user_id=?",
                LocalDateTime.class, session, member).toInstant(ZoneOffset.UTC).toEpochMilli() + 1;
        assertThat(liveEntry.confirmReservation(member, study, session, pending.reservationId(), joinedAfterExpiry)).isFalse();
        var acquired = reserve(waiting, session, UUID.randomUUID());
        assertThat(liveEntry.releaseReservation(member, session, pending.reservationId(), JOINED_AT_MS)).isFalse();
        assertThat(liveEntry.confirmReservation(waiting, study, session, acquired.reservationId(), JOINED_AT_MS)).isTrue();
        sessions.end(leader, study, session);
        assertThat(db.queryForObject("select count(*) from session_entry_seats where session_id=?", Integer.class, session)).isZero();
        assertThat(liveEntry.confirmReservation(waiting, study, session, acquired.reservationId(), JOINED_AT_MS)).isFalse();
    }

    @Test
    void entryBanBlocksOnlyTheBannedMemberInThatSession() {
        long otherMember = outsider;
        db.update("insert into study_members(study_id, user_id) values (?, ?)", study, otherMember);
        long session = create();
        sessions.start(leader, study, session);
        var reserved = reserve(member, session, UUID.randomUUID());
        db.update("insert into session_entry_bans(session_id, user_id) values (?, ?)", session, member);

        fails(() -> liveEntry.join(member, study, session, false, UUID.randomUUID(), null), SessionErrorCode.ENTRY_BANNED);
        fails(() -> liveEntry.join(member, study, session, true, UUID.randomUUID(), null), SessionErrorCode.ENTRY_BANNED);
        fails(() -> liveEntry.confirmReservation(member, study, session, reserved.reservationId(), JOINED_AT_MS), SessionErrorCode.ENTRY_BANNED);
        liveEntry.join(otherMember, study, session, false, UUID.randomUUID(), null);
        assertThat(studies.detail(member, study).myRole()).isEqualTo(StudyRole.MEMBER);

        sessions.end(leader, study, session);
        long nextSession = create();
        sessions.start(leader, study, nextSession);
        liveEntry.join(member, study, nextSession, false, UUID.randomUUID(), null);
    }

    @Test
    void joinSeesBanCommittedAfterItsFirstRead() {
        long session = create();
        sessions.start(leader, study, session);
        try (var worker = Executors.newSingleThreadExecutor()) {
            fails(() -> transactions.executeWithoutResult(status -> {
                assertThat(db.queryForObject(
                        "select count(*) from session_entry_bans where session_id=? and user_id=?",
                        Integer.class, session, member)).isZero();
                CompletableFuture.runAsync(() -> db.update(
                        "insert into session_entry_bans(session_id, user_id) values (?, ?)", session, member), worker)
                        .orTimeout(10, TimeUnit.SECONDS).join();
                liveEntry.join(member, study, session, false, UUID.randomUUID(), null);
            }), SessionErrorCode.ENTRY_BANNED);
        }
    }

    @Test
    void joinWaitingForStudyLockSeesCommittedSessionEnd() throws Exception {
        long session = create();
        sessions.start(leader, study, session);

        try (var worker = Executors.newSingleThreadExecutor()) {
            var entryAttempt = transactions.execute(status -> {
                sessions.end(leader, study, session);
                clearInvocations(studyRows);
                var pending = worker.submit(() ->
                        fails(() -> liveEntry.join(member, study, session, false, UUID.randomUUID(), null), SessionErrorCode.PHASE));
                // 입장 요청이 같은 스터디의 잠금에 도달한 뒤 종료 트랜잭션을 커밋한다.
                verify(studyRows, timeout(10_000)).findAvailableForUpdate(study);
                return pending;
            });
            entryAttempt.get(10, TimeUnit.SECONDS);
        }
    }

    @Test void delegatedOperatorsCanCreateAndClosedStudyKeepsDraftsReadOnly() {
        studies.updatePermissions(leader, study, new StudyPermissionsUpdateIn(Map.of(CREATE_SESSION, PermissionScope.LEADER_AND_OPERATORS)));
        fails(this::create,SessionErrorCode.DENIED);
        studies.updateMemberRole(leader,study,member,StudyRole.OPERATOR);
        long s=create();
        studies.updateMemberRole(leader,study,member,StudyRole.MEMBER);
        fails(this::create,SessionErrorCode.DENIED);
        studies.close(leader,study,0);
        assertThat(detail(s).session().status()).isEqualTo(PREPARING);
        fails(()->sessions.start(leader,study,s),StudyErrorCode.STUDY_CLOSED);
        fails(()->sessions.create(leader,study,UUID.randomUUID(),EMPTY),StudyErrorCode.STUDY_CLOSED);
    }

    private List<String> race(Runnable first, Runnable second) throws Exception {
        var start=new CyclicBarrier(2);
        try(var workers=Executors.newFixedThreadPool(2)){
            var futures=new ArrayList<Future<String>>();
            for(var action:List.of(first,second)) futures.add(workers.submit(()->{
                start.await(5,TimeUnit.SECONDS);
                try { action.run(); return "OK"; } catch(BizException e){return e.getErrorCode().getCode();}
            }));
            return List.of(futures.getFirst().get(15,TimeUnit.SECONDS),futures.getLast().get(15,TimeUnit.SECONDS));
        }
    }

    @Test void materialsInheritTargetRightsAndScopeDownloads() {
        long s=create();
        prep.addCommon(member,study,s,new CommonTaskCreateIn("과제",null));
        long task=detail(s).commonTasks().getFirst().id();
        restrict(EDIT_SESSION);
        fails(()->materials.link(member,study,s,new MaterialLinkCreateIn(null,"공용","https://example.com")),SessionErrorCode.DENIED);
        materials.link(member,study,s,new MaterialLinkCreateIn(task,"읽기","https://example.com"));
        fails(()->materials.link(leader,study,s,new MaterialLinkCreateIn(null,"잘못된 링크","file:///tmp")),SessionErrorCode.BAD_LINK);
        files.upload(member,study,s,task,null,null,file("guide.txt"));
        var resource=detail(s).materials().getLast();
        assertThat(materials.download(member,study,s,resource.id()).sizeBytes()).isEqualTo(5);
        long otherSession=create();
        fails(()->materials.download(member,study,otherSession,resource.id()),SessionErrorCode.MISSING);
        fails(()->materials.download(outsider,study,s,resource.id()),StudyErrorCode.STUDY_NOT_FOUND);
        prep.removeCommon(leader,study,s,task,0);
        assertThat(detail(s).materials()).isEmpty();
        files.cleanObjects();
        verify(bucket,atLeastOnce()).delete(anyString());
    }

    @Test
    void downloadsAuthorizedFileWithItsOriginalNameAndBytes() throws Exception {
        long session = create();
        String filename = "준비 자료.txt";
        var upload = file(filename);
        files.upload(member, study, session, null, null, null, upload);
        long id = detail(session).materials().getFirst().id();
        String key = materials.download(member, study, session, id).objectKey();
        when(bucket.get(key)).thenReturn(new ByteArrayInputStream(upload.getBytes()));

        String path = "/api/studies/{study}/sessions/{session}/materials/{id}/download";
        var nonMember = user(new LoginUserDetails(new LoginAccount(outsider, "outside@example.test", null, "USER", true)));
        mvc.perform(get(path, study, session, id).with(nonMember))
                .andExpect(status().isNotFound());
        verify(bucket, never()).get(anyString());

        var participant = user(new LoginUserDetails(new LoginAccount(member, "member@example.test", null, "USER", true)));
        var response = mvc.perform(get(path, study, session, id).with(participant))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, upload.getSize()))
                .andExpect(content().bytes(upload.getBytes()))
                .andReturn().getResponse();
        var disposition = ContentDisposition.parse(response.getHeader(HttpHeaders.CONTENT_DISPOSITION));
        assertThat(disposition.isAttachment()).isTrue();
        assertThat(disposition.getFilename()).isEqualTo(filename);
        verify(bucket).get(key);
    }

    @Test void scanFailureQuotaAndFailedFinalizationLeaveNoSharedFiles() {
        long s=create();
        doThrow(SessionErrorCode.FILE_UNAVAILABLE.failure()).doNothing().when(scanner).scan(any(MultipartFile.class));
        fails(()->files.upload(member,study,s,null,null,null,file("fail.txt")),SessionErrorCode.FILE_UNAVAILABLE);
        assertThat(detail(s).materials()).isEmpty();
        for(int i=0;i<20;i++) files.upload(member,study,s,null,null,null,file("doc"+i+".txt"));
        fails(()->files.upload(member,study,s,null,null,null,file("extra.txt")),SessionErrorCode.FILE_LIMIT);
        var old=detail(s).materials().getFirst();
        doAnswer(call->{sessions.start(leader,study,s);return null;}).when(scanner).scan(any());
        fails(()->files.upload(member,study,s,null,old.id(),old.version(),file("replace.txt")),SessionErrorCode.PHASE);
        assertThat(materials.download(member,study,s,old.id()).title()).isEqualTo(old.title());
        verify(bucket,times(21)).put(anyString(),any(),anyLong(),anyString());
        files.cleanObjects();
    }

    @Test void departureDuringScanPreventsAttachment() {
        long s=create();
        doAnswer(call->{studies.leave(member,study);return null;}).when(scanner).scan(any());
        fails(()->files.upload(member,study,s,null,null,null,file("leaving.txt")),StudyErrorCode.STUDY_NOT_FOUND);
        assertThat(sessions.detail(leader,study,s).materials()).isEmpty();
        files.cleanObjects();
    }

    @Test void replacedAndDeletedFilesAreRetiredWithoutRemovingTheirReplacement() {
        long s=create();
        files.upload(member,study,s,null,null,null,file("old.txt"));
        var material=detail(s).materials().getFirst();
        String firstKey=materials.download(member,study,s,material.id()).objectKey();
        files.upload(member,study,s,null,material.id(),material.version(),file("new.txt"));
        String newKey=materials.download(member,study,s,material.id()).objectKey();
        files.cleanObjects();
        verify(bucket).delete(firstKey);
        verify(bucket,never()).delete(newKey);
        doThrow(SessionErrorCode.FILE_UNAVAILABLE.failure()).doNothing().when(bucket).delete(newKey);
        db.update("delete from studies where id=?",study);
        files.cleanObjects();
        assertThat(db.queryForObject("select claimed from session_file_objects where object_key=?",Boolean.class,newKey)).isTrue();
        db.update("update session_file_objects set not_before=utc_timestamp(6) where object_key=?",newKey);
        files.cleanObjects();
        verify(bucket,times(2)).delete(newKey);
        assertThat(db.queryForObject("select count(*) from session_file_objects where object_key=?",Integer.class,newKey)).isZero();
    }

    private MockMultipartFile file(String name) {
        return new MockMultipartFile("file",name,"text/plain","hello".getBytes(StandardCharsets.UTF_8));
    }
}
