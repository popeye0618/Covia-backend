package com.covia.api.studysession;

import com.covia.api.study.dto.StudyPermissionsUpdateIn;
import com.covia.api.study.enums.PermissionScope;
import com.covia.api.study.enums.StudyAction;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.service.StudyInviteService;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.LiveFixture.Disconnect;
import com.covia.api.studysession.LiveFixture.Exit;
import com.covia.api.studysession.dto.AnswerUpdateIn;
import com.covia.api.studysession.dto.CommonTaskCheckIn;
import com.covia.api.studysession.dto.CommonTaskCreateIn;
import com.covia.api.studysession.dto.DiscussionTextIn;
import com.covia.api.studysession.dto.PersonalTaskCreateIn;
import com.covia.api.studysession.dto.PersonalTaskUpdateIn;
import com.covia.api.studysession.dto.QuestionUpdateIn;
import com.covia.api.studysession.enums.QuestionState;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.service.DiscussionService;
import com.covia.api.studysession.service.PreparationService;
import com.covia.api.studysession.service.SessionService;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.covia.api.studysession.LiveApi.fails;
import static com.covia.api.studysession.LiveApi.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 강퇴가 회차·화상 자리에 미치는 결과와 다른 요청과의 경합. {@link LiveFixture}를 쓰려고 이 패키지에 둔다.
 * 테스트에는 LiveKit 설정이 없어 예약 실행이 끊기 작업을 가져가지 않는다.
 */
@SpringBootTest(properties = {"app.study-session.start-enabled=true", "app.study.lifecycle-enabled=true"})
class StudyMemberRemovalSessionIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired StudyService studies;
    @Autowired SessionService sessions;
    @Autowired PreparationService preparation;
    @Autowired DiscussionService discussion;
    @Autowired StudyInviteService invites;
    @Autowired WebApplicationContext web;
    @MockitoSpyBean LiveDisconnectTasks tasks;
    private MockMvc mvc;
    private LiveFixture fixture;
    private LockOverlap overlap;
    private long leader;
    private long member;
    private long operator;
    private long study;
    private long session;

    @BeforeEach
    void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        fixture = new LiveFixture(web);
        overlap = new LockOverlap(web);
        leader = fixture.leader;
        study = fixture.createStudy();
        member = fixture.addMember(study);
        // 요청자의 회원 ID가 대상보다 크다.
        operator = fixture.addMember(study);
        studies.updateMemberRole(leader, study, operator, StudyRole.OPERATOR);
        studies.updatePermissions(leader, study, new StudyPermissionsUpdateIn(
                Map.of(StudyAction.REMOVE_STUDY_MEMBER, PermissionScope.LEADER_AND_OPERATORS)));
        session = fixture.startSession(study);
    }

    @AfterEach
    void clean() {
        fixture.clean();
    }

    @Test
    void removalFreesOnlyTheTargetsSeatInThisStudyAndRequestsItsDisconnect() throws Exception {
        long otherStudy = fixture.createStudy();
        fixture.addToStudy(otherStudy, member);
        long otherSession = fixture.startSession(otherStudy);
        var reservation = fixture.reserve(member, study, session);
        fixture.reserve(leader, study, session);
        fixture.reserve(member, otherStudy, otherSession);
        fixture.clearTasks(session);
        fixture.clearTasks(otherSession);

        remove(leader).andExpect(status().isOk());

        assertThat(fixture.seatedIn(session)).containsExactly(leader);
        assertThat(fixture.disconnectsOf(session)).containsExactly(new Disconnect(member, reservation));
        assertThat(fixture.seatedIn(otherSession)).containsExactly(member);
        assertThat(fixture.tasksOf(otherSession)).isEmpty();
    }

    /** 자리를 비운 뒤 끊기 작업을 남기다 실패한다. 멤버십만 끝나거나 자리만 비면 안 된다. */
    @Test
    void failedRemovalRestoresTheMembershipAndTheSeat() throws Exception {
        fixture.reserve(member, study, session);
        fixture.clearTasks(session);
        var membership = membership();
        doThrow(new DataAccessResourceFailureException("작업 저장 실패")).when(tasks)
                .enqueueMember(eq(session), eq(member), any());

        remove(leader).andExpect(status().isInternalServerError());

        assertThat(membership()).isEqualTo(membership);
        assertThat(fixture.seatedIn(session)).containsExactly(member);
        assertThat(fixture.tasksOf(session)).isEmpty();
    }

    @Test
    void removedMemberLosesTheStudyInTheSameLoginButKeepsOtherStudies() throws Exception {
        long otherStudy = fixture.createStudy();
        fixture.addToStudy(otherStudy, member);
        var browser = MockMvcBuilders.webAppContextSetup(web)
                .addFilters(web.getBean("springSessionRepositoryFilter", Filter.class)).apply(springSecurity()).build();
        String email = db.queryForObject("select provider_subject from auth_identities where user_id=?", String.class, member);
        var login = browser.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, LiveFixture.PASSWORD)))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("SESSION");
        String path = "/api/studies/" + study;
        var hidden = List.of(path, path + "/members", path + "/sessions", path + "/sessions/" + session);
        try {
            for (String url : hidden) {
                browser.perform(get(url).cookie(login)).andExpect(status().isOk());
            }

            remove(leader).andExpect(status().isOk());

            for (String url : hidden) {
                browser.perform(get(url).cookie(login)).andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("STUDY_ERR-001"));
            }
            browser.perform(get("/api/studies").cookie(login)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].id").value(otherStudy));
        } finally {
            browser.perform(post("/api/auth/logout").cookie(login).with(csrf())).andExpect(status().isOk());
        }
    }

    /** 강퇴해도 쓴 것이 그대로 남고, 해제된 뒤 새 초대로 돌아오면 이어서 고칠 수 있다. */
    @Test
    void preparationQuestionsAndAnswersOfTheRemovedMemberRemainTheirsAfterRejoining() throws Exception {
        long preparing = fixture.createSession(study);
        preparation.addCommon(leader, study, preparing, new CommonTaskCreateIn("공통 준비", null));
        long common = sessions.detail(leader, study, preparing).commonTasks().getFirst().id();
        preparation.check(member, study, preparing, common, new CommonTaskCheckIn(true, 0L));
        preparation.addPersonal(member, study, preparing, new PersonalTaskCreateIn(null, "개인 준비"));
        discussion.ask(member, study, preparing, new DiscussionTextIn("질문"));
        long question = sessions.detail(leader, study, preparing).questions().getFirst().id();
        discussion.answer(member, study, preparing, question, new DiscussionTextIn("답변"));
        var before = sessions.detail(leader, study, preparing);
        assertThat(before.commonTasks().getFirst().checkedBy()).containsExactly(member);
        assertThat(before.personalTasks()).hasSize(1);
        assertThat(before.questions().getFirst().answers()).hasSize(1);

        remove(leader).andExpect(status().isOk());

        assertThat(sessions.detail(leader, study, preparing)).isEqualTo(before);

        studies.releaseRemovedMember(leader, study, member);
        invites.join(member, fixture.issueCode(study));
        preparation.editPersonal(member, study, preparing, before.personalTasks().getFirst().id(),
                new PersonalTaskUpdateIn(0L, "고친 준비"));
        discussion.update(member, study, preparing, question,
                new QuestionUpdateIn(0L, "고친 질문", QuestionState.RESOLVED, "정리"));
        discussion.editAnswer(member, study, preparing, question, before.questions().getFirst().answers().getFirst().id(),
                new AnswerUpdateIn(0L, "고친 답변"));

        var edited = sessions.detail(leader, study, preparing);
        assertThat(edited.commonTasks()).isEqualTo(before.commonTasks());
        assertThat(edited.personalTasks()).singleElement().satisfies(task -> {
            assertThat(task.ownerId()).isEqualTo(member);
            assertThat(task.content()).isEqualTo("고친 준비");
        });
        assertThat(edited.questions()).singleElement().satisfies(saved -> {
            assertThat(saved.authorId()).isEqualTo(member);
            assertThat(saved.content()).isEqualTo("고친 질문");
            assertThat(saved.state()).isEqualTo(QuestionState.RESOLVED);
            assertThat(saved.summary()).isEqualTo("정리");
            assertThat(saved.answers()).singleElement().satisfies(answer -> {
                assertThat(answer.authorId()).isEqualTo(member);
                assertThat(answer.content()).isEqualTo("고친 답변");
            });
        });
    }

    @Test
    void liveEntryQueuedBehindRemovalFindsNoStudy() throws Exception {
        overlap.run(() -> remove(leader).andExpect(status().isOk()),
                () -> fails(() -> fixture.reserve(member, study, session), StudyErrorCode.STUDY_NOT_FOUND));

        assertThat(membership()).containsEntry("member_status", "REMOVED");
        assertThat(fixture.seatedIn(session)).isEmpty();
    }

    @Test
    void removalQueuedBehindLiveEntryFreesTheNewSeat() throws Exception {
        var reservation = new AtomicReference<UUID>();

        overlap.run(() -> reservation.set(fixture.reserve(member, study, session)),
                () -> remove(leader).andExpect(status().isOk()));

        assertThat(membership()).containsEntry("member_status", "REMOVED");
        assertThat(fixture.seatedIn(session)).isEmpty();
        assertThat(fixture.disconnectsOf(session)).as("입장과 강퇴가 하나씩 남긴다")
                .containsExactly(new Disconnect(member, null), new Disconnect(member, reservation.get()));
    }

    @ParameterizedTest
    @EnumSource
    void exitQueuedBehindRemovalKeepsTheMemberRemoved(Exit exit) throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> remove(leader).andExpect(status().isOk()), () -> {
            if (exit == Exit.LEAVE) {
                fails(() -> fixture.exit(member, study, exit), StudyErrorCode.STUDY_NOT_FOUND);
            } else {
                fixture.exit(member, study, exit);
            }
        });

        assertThat(membership()).containsEntry("member_status", "REMOVED");
        assertThat(fixture.seatedIn(session)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void removalQueuedBehindExitFindsNoActiveMember(Exit exit) throws Exception {
        fixture.reserve(member, study, session);

        overlap.run(() -> fixture.exit(member, study, exit), () -> rejects(remove(leader), 404, "STUDY_ERR-006"));

        assertThat(membership()).as("스스로 나간 회원으로 남는다").containsEntry("member_status", "LEFT");
        assertThat(fixture.seatedIn(session)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = StudyRole.class, names = {"OPERATOR", "LEADER"})
    void promotionQueuedBehindRemovalFindsNoActiveMember(StudyRole promoted) throws Exception {
        overlap.run(() -> remove(leader).andExpect(status().isOk()),
                () -> fails(() -> fixture.promote(member, study, promoted), StudyErrorCode.ACTIVE_MEMBER_NOT_FOUND));

        assertThat(membership()).containsEntry("member_status", "REMOVED").containsEntry("member_role", "MEMBER");
        assertThat(studies.detail(leader, study).myRole()).isEqualTo(StudyRole.LEADER);
    }

    /** 운영자가 스터디원의 강퇴를 요청한 사이 대상이 운영자나 스터디장이 되었다. */
    @ParameterizedTest
    @CsvSource({"OPERATOR, 403, STUDY_ERR-012", "LEADER, 409, STUDY_ERR-013"})
    void removalQueuedBehindAPromotionChecksTheNewRole(StudyRole promoted, int status, String code) throws Exception {
        overlap.run(() -> fixture.promote(member, study, promoted), () -> rejects(remove(operator), status, code));

        assertThat(studies.detail(member, study).myRole()).isEqualTo(promoted);
    }

    /** 나간 회원이 같은 새 초대를 두 번 보냈다. 기존 멤버십 하나만 되살아나고 두 요청 모두 성공한다. */
    @Test
    void simultaneousRejoinsWithTheSameInvitationReviveOneMembership() throws Exception {
        studies.leave(member, study);
        var left = membership();
        var invitation = fixture.issueCode(study);

        overlap.run(() -> invites.join(member, invitation), () -> invites.join(member, invitation));

        assertThat(membership()).containsEntry("id", left.get("id")).containsEntry("member_status", "ACTIVE");
    }

    /** 요청자부터 잠그면 서로를 다루는 두 요청이 교착될 수 있다. */
    @Test
    void removalLocksAccountsInIdOrderBeforeTheStudy() throws Exception {
        assertThat(member).isLessThan(operator);

        overlap.run(() -> lock("users", member, ""), () -> remove(operator).andExpect(status().isOk()),
                () -> assertThatCode(() -> {
                    lock("users", operator, " nowait");
                    lock("studies", study, " nowait");
                }).as("대상을 기다리는 동안 잠그면 안 되는 행").doesNotThrowAnyException());

        assertThat(membership()).containsEntry("member_status", "REMOVED");
    }

    private void lock(String table, long id, String option) {
        db.queryForObject("select id from " + table + " where id=? for update" + option, Long.class, id);
    }

    /** {@link #member}를 강퇴한다. */
    private ResultActions remove(long caller) throws Exception {
        return mvc.perform(delete("/api/studies/{study}/members/{member}", study, member).with(csrf())
                .with(login(caller)));
    }

    private static void rejects(ResultActions result, int status, String code) throws Exception {
        result.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    private Map<String, Object> membership() {
        return db.queryForMap("select * from study_members where study_id=? and user_id=?", study, member);
    }
}
