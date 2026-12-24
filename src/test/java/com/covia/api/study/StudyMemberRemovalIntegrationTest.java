package com.covia.api.study;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.mail.api.EmailMessage;
import com.covia.api.global.mail.api.EmailSender;
import com.covia.api.global.util.InviteTokenGenerator;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.dto.StudyPermissionsUpdateIn;
import com.covia.api.study.enums.PermissionScope;
import com.covia.api.study.enums.StudyAction;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.service.StudyService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 강퇴·강퇴 목록·해제의 권한과 재참여. 화상 자리와 경합은 studysession의 StudyMemberRemovalSessionIntegrationTest에 있다. */
@SpringBootTest(properties = "app.study.lifecycle-enabled=true")
class StudyMemberRemovalIntegrationTest {
    private static final long UNKNOWN = Long.MAX_VALUE;

    @Autowired WebApplicationContext context;
    @Autowired UserRegistration registration;
    @Autowired StudyService studies;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired StringRedisTemplate redis;
    @Value("${app.study-invite.namespace}") String inviteNamespace;
    @MockitoBean EmailSender emailSender;

    private final List<Account> accounts = new ArrayList<>();
    private final List<String> codes = new ArrayList<>();
    private MockMvc mvc;
    private Account leader;
    private Account operator;
    private Account member;
    private long studyId;

    /** 응답의 상태와 코드. */
    private enum Outcome {
        OK(200, "COM_SUC-001"),
        STUDY_NOT_FOUND(404, "STUDY_ERR-001"),
        LEADER_REQUIRED(403, "STUDY_ERR-005"),
        NOT_ACTIVE_MEMBER(404, "STUDY_ERR-006"),
        STUDY_CLOSED(409, "STUDY_ERR-008"),
        DENIED(403, "STUDY_ERR-012"),
        TARGET_IS_LEADER(409, "STUDY_ERR-013"),
        NOT_REMOVED(404, "STUDY_ERR-014"),
        INVALID_INVITE(404, "INVITE_ERR-001"),
        OTHER_RECIPIENT(403, "INVITE_ERR-003"),
        REJOIN_BLOCKED(409, "INVITE_ERR-005"),
        RECIPIENT_REMOVED(409, "INVITE_ERR-008");

        private final int status;
        private final String code;

        Outcome(int status, String code) {
            this.status = status;
            this.code = code;
        }
    }

    /** 초대로 참여하는 세 가지 방법. */
    private enum InvitePath { SHARED_CODE, EMAIL_TOKEN, RECEIVED_LIST }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        leader = register("스터디장");
        studyId = createStudy(leader);
        operator = join(studyId, register("운영자"), "OPERATOR");
        member = join(studyId, register("스터디원"), "MEMBER");
    }

    @AfterEach
    void clean() {
        for (String code : codes) {
            redis.delete(inviteNamespace + ":code:" + code);
        }
        for (Account account : accounts) {
            jdbc.update("""
                    delete m from study_members m join studies s on s.id=m.study_id
                    where s.created_by_user_id=? and m.guest_id is not null
                    """, account.id());
            jdbc.update("delete g from study_guests g join studies s on s.id=g.study_id where s.created_by_user_id=?", account.id());
            jdbc.update("delete from studies where created_by_user_id=?", account.id());
        }
        for (Account account : accounts) {
            jdbc.update("delete from auth_identities where user_id=?", account.id());
            jdbc.update("delete from users where id=?", account.id());
        }
    }

    @ParameterizedTest(name = "{0}, {1}")
    @CsvSource(useHeadersInDisplayName = true, textBlock = """
            요청자,   권한 범위,            자신,             스터디장,         운영자, 스터디원, 목록,   해제
            LEADER,   LEADER_ONLY,          TARGET_IS_LEADER, TARGET_IS_LEADER, OK,     OK,       OK,     OK
            LEADER,   LEADER_AND_OPERATORS, TARGET_IS_LEADER, TARGET_IS_LEADER, OK,     OK,       OK,     OK
            OPERATOR, LEADER_ONLY,          DENIED,           DENIED,           DENIED, DENIED,   DENIED, LEADER_REQUIRED
            OPERATOR, LEADER_AND_OPERATORS, DENIED,           TARGET_IS_LEADER, DENIED, OK,       OK,     LEADER_REQUIRED
            MEMBER,   LEADER_ONLY,          DENIED,           DENIED,           DENIED, DENIED,   DENIED, LEADER_REQUIRED
            MEMBER,   LEADER_AND_OPERATORS, DENIED,           DENIED,           DENIED, DENIED,   DENIED, LEADER_REQUIRED
            """)
    void roleAndDelegatedScopeDecideWhoCanBeRemovedAndWhoSeesOrReleasesTheRemoved(
            StudyRole callerRole, PermissionScope scope, Outcome self, Outcome toLeader, Outcome toOperator, Outcome toMember,
            Outcome list, Outcome release) throws Exception {
        delegate(scope);
        var caller = switch (callerRole) {
            case LEADER -> leader;
            case OPERATOR -> operator;
            case MEMBER -> member;
        };
        var otherOperator = join(studyId, register("다른 운영자"), "OPERATOR");
        var otherMember = join(studyId, register("다른 스터디원"), "MEMBER");
        var removed = join(studyId, register("강퇴된 회원"), "MEMBER");
        setMembership(removed, "REMOVED");

        expect(removedMembers(caller), list);
        assertRemoval(caller, caller, self);
        assertRemoval(caller, leader, toLeader);
        assertRemoval(caller, otherOperator, toOperator);
        assertRemoval(caller, otherMember, toMember);

        assertChange(releaseRequest(studyId, removed.id()), caller, removed, release, "LEFT");
    }

    /** 권한이 있는 운영자라도 지금 그 스터디의 활성 멤버가 아니면 스터디가 있는지도 알 수 없다. */
    @ParameterizedTest
    @ValueSource(strings = {"참여한 적 없음", "LEFT", "REMOVED", "정지된 계정", "삭제된 스터디", "없는 스터디"})
    void callerWithoutActiveMembershipFindsNoStudy(String state) throws Exception {
        delegate(PermissionScope.LEADER_AND_OPERATORS);
        var removed = join(studyId, register("강퇴된 회원"), "MEMBER");
        setMembership(removed, "REMOVED");
        var caller = operator;
        long study = studyId;
        switch (state) {
            case "참여한 적 없음" -> caller = register("외부인");
            case "LEFT", "REMOVED" -> setMembership(operator, state);
            case "정지된 계정" -> setAccount(operator, "SUSPENDED");
            case "삭제된 스터디" -> jdbc.update("update studies set deleted_at=now() where id=?", studyId);
            default -> study = UNKNOWN;
        }
        var before = memberships();

        expect(perform(caller, removeRequest(study, member.id())), Outcome.STUDY_NOT_FOUND);
        expect(perform(caller, listRequest(study)), Outcome.STUDY_NOT_FOUND);
        expect(perform(caller, releaseRequest(study, removed.id())), Outcome.STUDY_NOT_FOUND);

        assertThat(memberships()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"참여한 적 없음", "LEFT", "REMOVED", "다른 스터디 멤버", "SUSPENDED", "DORMANT", "WITHDRAWN", "없는 회원"})
    void onlyAnActiveMemberOfTheStudyCanBeRemoved(String state) throws Exception {
        long target = member.id();
        switch (state) {
            case "참여한 적 없음" -> target = register("외부인").id();
            case "LEFT", "REMOVED" -> setMembership(member, state);
            case "다른 스터디 멤버" -> target = join(createStudy(leader), register("다른 스터디원"), "MEMBER").id();
            case "SUSPENDED", "DORMANT", "WITHDRAWN" -> setAccount(member, state);
            default -> target = UNKNOWN;
        }
        var before = memberships();

        expect(remove(leader, target), Outcome.NOT_ACTIVE_MEMBER);

        assertThat(memberships()).isEqualTo(before);
    }

    /** 요청자의 멤버십, 스터디 종료, 요청자의 권한, 대상 순서다. 앞에서 거절되면 대상이 있는지 알리지 않는다. */
    @Test
    void rejectsByMembershipThenClosureThenPermissionThenTarget() throws Exception {
        var outsider = register("외부인");
        var before = memberships();

        expect(remove(member, UNKNOWN), Outcome.DENIED);
        expect(release(member, UNKNOWN), Outcome.LEADER_REQUIRED);

        close();
        for (long target : List.of(member.id(), UNKNOWN)) {
            expect(remove(outsider, target), Outcome.STUDY_NOT_FOUND);
            expect(release(outsider, target), Outcome.STUDY_NOT_FOUND);
            for (var caller : List.of(member, leader)) {
                expect(remove(caller, target), Outcome.STUDY_CLOSED);
                expect(release(caller, target), Outcome.STUDY_CLOSED);
            }
        }
        assertThat(memberships()).isEqualTo(before);
    }

    @Test
    void changesRequireAMemberLoginAndACsrfToken() throws Exception {
        var removed = join(studyId, register("강퇴된 회원"), "MEMBER");
        setMembership(removed, "REMOVED");
        var before = memberships();
        var guest = user("guest").roles("GUEST");

        mvc.perform(listRequest(studyId)).andExpect(status().isUnauthorized());
        mvc.perform(listRequest(studyId).with(guest)).andExpect(status().isForbidden());
        for (boolean removal : List.of(true, false)) {
            mvc.perform(change(removal, removed).with(csrf())).andExpect(status().isUnauthorized());
            mvc.perform(change(removal, removed).with(user(principal(leader)))).andExpect(status().isForbidden());
            mvc.perform(change(removal, removed).with(guest).with(csrf())).andExpect(status().isForbidden());
        }
        assertThat(memberships()).isEqualTo(before);

        for (boolean removal : List.of(true, false)) {
            expect(perform(leader, change(removal, removed)), Outcome.OK);
        }
    }

    /** 강퇴 시각이 같으면 나중에 생긴 멤버십이 먼저다. 정지·휴면 계정은 보이고 탈퇴한 계정은 보이지 않는다. */
    @Test
    void listShowsOnlyThisStudysRemovedAccountsFromTheMostRecent() throws Exception {
        var first = removedAt(studyId, "먼저 가입", "2026-03-02T10:20:30.123456");
        var second = removedAt(studyId, "다음 가입", "2026-03-03T10:20:30");
        var dormant = removedAt(studyId, "휴면 계정", "2026-03-01T10:20:30");
        setAccount(dormant, "DORMANT");
        var suspended = removedAt(studyId, "같은 시각에 강퇴된 정지 계정", "2026-03-02T10:20:30.123456");
        setAccount(suspended, "SUSPENDED");
        removedAt(createStudy(leader), "다른 스터디에서 강퇴", "2026-03-04T10:20:30");
        var withdrawn = removedAt(studyId, "강퇴 뒤 탈퇴", "2026-03-04T10:20:30");
        setAccount(withdrawn, "WITHDRAWN");
        setMembership(member, "LEFT");
        addRemovedGuest();

        var data = data(removedMembers(leader));

        assertThat(data).extracting(row -> row.get("userId").asLong(), row -> row.get("displayName").asString(),
                        row -> LocalDateTime.parse(row.get("removedAt").asString()))
                .containsExactly(
                        tuple(second.id(), "다음 가입", LocalDateTime.parse("2026-03-03T10:20:30")),
                        tuple(suspended.id(), "같은 시각에 강퇴된 정지 계정", LocalDateTime.parse("2026-03-02T10:20:30.123456")),
                        tuple(first.id(), "먼저 가입", LocalDateTime.parse("2026-03-02T10:20:30.123456")),
                        tuple(dormant.id(), "휴면 계정", LocalDateTime.parse("2026-03-01T10:20:30")));
        assertThat(data).allSatisfy(row ->
                assertThat(row.propertyNames()).containsExactlyInAnyOrder("userId", "displayName", "removedAt"));
    }

    @Test
    void closedStudyKeepsItsRemovedListReadableWithinTheSamePermission() throws Exception {
        delegate(PermissionScope.LEADER_AND_OPERATORS);
        var removed = removedAt(studyId, "강퇴된 회원", "2026-03-01T10:20:30");
        close();

        for (var caller : List.of(leader, operator)) {
            assertThat(data(removedMembers(caller))).extracting(row -> row.get("userId").asLong()).containsExactly(removed.id());
        }
        expect(removedMembers(member), Outcome.DENIED);
    }

    @Test
    void removalAndReleaseAffectOnlyTheRequestedStudy() throws Exception {
        long otherStudy = createStudy(leader);
        join(otherStudy, member, "OPERATOR");
        long unjoinedStudy = createStudy(leader);

        expect(remove(leader, member.id()), Outcome.OK);

        assertThat(studies.list(member.id())).singleElement().satisfies(study -> {
            assertThat(study.id()).isEqualTo(otherStudy);
            assertThat(study.myRole()).isEqualTo(StudyRole.OPERATOR);
        });
        assertThat(data(perform(leader, listRequest(otherStudy)))).isEmpty();
        expect(perform(leader, releaseRequest(otherStudy, member.id())), Outcome.NOT_REMOVED);
        assertThat(data(removedMembers(leader))).extracting(row -> row.get("userId").asLong()).containsExactly(member.id());
        invite(unjoinedStudy, member).andExpect(status().isCreated());
    }

    /**
     * 강퇴 목록에 있으면 계정이 정지·휴면이어도 초대할 수 없다. 탈퇴한 계정은 목록에 없으므로 막지 않는다.
     * 공유 코드는 강퇴된 회원을 가려 발급할 수 없으므로 강퇴 뒤에 발급된 초대도 참여할 때 거절해야 한다.
     */
    @Test
    void removedMemberCannotReturnWithAnyInvitationNorBeInvitedAgain() throws Exception {
        String oldCode = issueCode();
        var target = register("초대로 참여한 회원");
        String token = sendInvite(target);
        expect(use(InvitePath.EMAIL_TOKEN, target, token), Outcome.OK);
        expect(remove(leader, target.id()), Outcome.OK);
        String newCode = issueCode();
        clearInvocations(emailSender);
        var memberships = memberships();
        var invites = invites();

        for (String state : List.of("SUSPENDED", "DORMANT", "ACTIVE")) {
            setAccount(target, state);
            expect(invite(studyId, target), Outcome.RECIPIENT_REMOVED);
        }
        verifyNoInteractions(emailSender);
        assertThat(invites()).isEqualTo(invites);

        for (String code : List.of(oldCode, newCode)) {
            expect(use(InvitePath.SHARED_CODE, target, code), Outcome.REJOIN_BLOCKED)
                    .andExpect(jsonPath("$.message").value("나가거나 강퇴된 스터디에는 현재 초대로 참여할 수 없습니다. 새 초대가 필요합니다."));
        }
        for (int minutesAfterRemoval : List.of(0, 1)) {
            jdbc.update("update study_invites set created_at=created_at + interval ? minute where study_id=?",
                    minutesAfterRemoval, studyId);
            expect(use(InvitePath.EMAIL_TOKEN, target, token), Outcome.REJOIN_BLOCKED);
            expect(use(InvitePath.RECEIVED_LIST, target, token), Outcome.REJOIN_BLOCKED);
        }
        setAccount(target, "WITHDRAWN");
        invite(studyId, target).andExpect(status().isCreated());
        assertThat(memberships()).isEqualTo(memberships);
    }

    /** 강퇴된 수신자를 함께 찾도록 바뀐 조회가, 활성 계정만 이미 참여 중으로 보던 기존 규칙을 바꾸지 않는다. */
    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "DORMANT"})
    void participatingMemberWithAnInactiveAccountCanStillBeInvited(String state) throws Exception {
        setAccount(member, state);

        invite(studyId, member).andExpect(status().isCreated());
    }

    /** 참여 중에 초대를 다시 쓰면 역할과 가입 시각이 그대로고, 나간 뒤에는 새 초대로만 일반 스터디원이 된다. */
    @ParameterizedTest
    @EnumSource
    void formerOperatorReturnsAsAMemberOnlyWithAnInvitationIssuedAfterLeaving(InvitePath path) throws Exception {
        var target = register("나갔던 운영자");
        String old = issue(path, target);
        expect(use(path, target, old), Outcome.OK);
        studies.updateMemberRole(leader.id(), studyId, target.id(), StudyRole.OPERATOR);
        var participating = membership(target);
        expect(use(path, target, old), Outcome.OK).andExpect(jsonPath("$.data.myRole").value("OPERATOR"));
        assertThat(membership(target)).isEqualTo(participating);

        studies.leave(target.id(), studyId);
        var left = membership(target);

        expect(use(path, target, old), Outcome.REJOIN_BLOCKED);
        assertThat(membership(target)).isEqualTo(left);

        String emailToken = sendInvite(target);
        String fresh = path == InvitePath.SHARED_CODE ? issueCode() : emailToken;
        assertRejoins(target, left, path, fresh, emailToken);

        studies.leave(target.id(), studyId);
        expect(use(path, target, fresh), Outcome.REJOIN_BLOCKED);
    }

    /** 해제 시각부터 스스로 나간 회원과 같다. 강퇴 중에 발급된 초대는 해제한 뒤에도 쓸 수 없다. */
    @Test
    void releasedOperatorReturnsAsAMemberOnlyWithAnInvitationIssuedAfterTheRelease() throws Exception {
        studies.leave(member.id(), studyId);
        expect(remove(leader, operator.id()), Outcome.OK);
        assertThat(data(removedMembers(leader))).singleElement().satisfies(row -> {
            assertThat(row.get("userId").asLong()).isEqualTo(operator.id());
            assertThat(LocalDateTime.parse(row.get("removedAt").asString())).isEqualTo(membership(operator).get("left_at"));
        });
        String issuedWhileRemoved = issueCode();

        expect(release(leader, operator.id()), Outcome.OK);

        var released = membership(operator);
        assertThat(data(removedMembers(leader))).isEmpty();
        assertThat(studies.list(operator.id())).as("해제만으로 다시 참여하지 않는다").isEmpty();
        expect(use(InvitePath.SHARED_CODE, operator, issuedWhileRemoved), Outcome.REJOIN_BLOCKED);
        assertThat(membership(operator)).isEqualTo(released);
        String emailToken = sendInvite(operator);
        assertRejoins(operator, released, InvitePath.EMAIL_TOKEN, emailToken, emailToken);
    }

    /** 초대의 발급 시각은 UTC, 나간 시각은 서울 시각으로 저장된다. 나간 시각이 없는 옛 기록은 막지 않는다. */
    @ParameterizedTest
    @CsvSource({"0, REJOIN_BLOCKED", "1, OK", ", OK"})
    void invitationMustBeIssuedLaterThanTheRecordedLeavingTime(Integer microsecondsAfterLeaving, Outcome expected) throws Exception {
        studies.leave(member.id(), studyId);
        String token = sendInvite(member);
        jdbc.update("""
                update study_members m join study_invites i on i.study_id=m.study_id
                set m.left_at=i.created_at + interval 9 hour - interval ? microsecond
                where m.study_id=? and m.user_id=?
                """, microsecondsAfterLeaving, studyId, member.id());

        expect(use(InvitePath.EMAIL_TOKEN, member, token), expected);
    }

    /** 나간 뒤에 발급된 초대라도 처음 참여하는 회원과 똑같이 검사한다. */
    @ParameterizedTest
    @CsvSource({"만료, INVALID_INVITE", "취소, INVALID_INVITE", "이전 스터디장의 초대, INVALID_INVITE",
            "종료된 스터디, INVALID_INVITE", "다른 회원의 초대, OTHER_RECIPIENT"})
    void formerMemberCannotReturnWithAnUnusableInvitation(String reason, Outcome expected) throws Exception {
        studies.leave(member.id(), studyId);
        String token = sendInvite(reason.equals("다른 회원의 초대") ? register("다른 회원") : member);
        String code = issueCode();
        boolean blocksSharedCode = false;
        switch (reason) {
            case "만료" -> jdbc.update("update study_invites set expires_at='2000-01-01' where study_id=?", studyId);
            case "취소" -> jdbc.update("update study_invites set revoked_at=now() where study_id=?", studyId);
            case "이전 스터디장의 초대" -> {
                studies.transferLeadership(leader.id(), studyId, operator.id(), 0);
                blocksSharedCode = true;
            }
            case "종료된 스터디" -> {
                close();
                blocksSharedCode = true;
            }
            default -> { }
        }
        var before = memberships();

        expect(use(InvitePath.EMAIL_TOKEN, member, token), expected);
        expect(use(InvitePath.RECEIVED_LIST, member, token), expected);
        if (blocksSharedCode) {
            expect(use(InvitePath.SHARED_CODE, member, code), expected);
        }

        assertThat(memberships()).isEqualTo(before);
    }

    /** 강퇴 목록과 같은 기준이다. 정지·휴면 계정은 해제할 수 있고, 강퇴 뒤 탈퇴한 계정은 해제할 수 없다. */
    @Test
    void onlyMembersOnTheRemovedListCanBeReleased() throws Exception {
        studies.leave(member.id(), studyId);
        var withdrawn = removedAt(studyId, "강퇴 뒤 탈퇴", "2026-03-01T10:20:30");
        setAccount(withdrawn, "WITHDRAWN");
        var suspended = removedAt(studyId, "정지된 계정", "2026-03-01T10:20:30");
        setAccount(suspended, "SUSPENDED");
        var dormant = removedAt(studyId, "휴면 계정", "2026-03-01T10:20:30");
        setAccount(dormant, "DORMANT");
        var before = memberships();

        for (long target : List.of(operator.id(), member.id(), withdrawn.id(), register("외부인").id(), UNKNOWN)) {
            expect(release(leader, target), Outcome.NOT_REMOVED);
        }
        assertThat(memberships()).isEqualTo(before);

        for (var releasable : List.of(suspended, dormant)) {
            assertChange(releaseRequest(studyId, releasable.id()), leader, releasable, Outcome.OK, "LEFT");
        }
    }

    /** 새 행을 만들지 않고 나간 기록을 일반 스터디원으로 되살리며, 어느 경로로 참여하든 받은 이메일 초대를 수락 처리한다. */
    private void assertRejoins(Account account, Map<String, Object> left, InvitePath path, String invitation,
                               String emailToken) throws Exception {
        assertThat(left).containsEntry("member_status", "LEFT");
        long emailInviteId = inviteId(emailToken);
        for (var pending : List.of(sentInvites(), receivedInvites(account))) {
            assertThat(pending).extracting(row -> row.get("id").asLong()).containsExactly(emailInviteId);
        }
        var requestedAt = LocalDateTime.now();

        expect(use(path, account, invitation), Outcome.OK).andExpect(jsonPath("$.data.myRole").value("MEMBER"));

        var rejoined = membership(account);
        assertRecordedSince(requestedAt, rejoined.get("joined_at"));
        var expected = new HashMap<>(left);
        expected.putAll(Map.of("member_status", "ACTIVE", "member_role", "MEMBER", "joined_at", rejoined.get("joined_at")));
        expected.put("left_at", null);
        assertThat(rejoined).isEqualTo(expected);
        var accepted = jdbc.queryForMap("select used_at,used_by_user_id from study_invites where id=?", emailInviteId);
        assertThat(accepted.get("used_at")).isNotNull();
        assertThat(accepted.get("used_by_user_id")).isEqualTo(account.id());
        assertThat(sentInvites()).isEmpty();
        assertThat(receivedInvites(account)).isEmpty();
    }

    private void assertRemoval(Account caller, Account target, Outcome expected) throws Exception {
        assertChange(removeRequest(studyId, target.id()), caller, target, expected, "REMOVED");
    }

    /** 거절되면 어떤 멤버십도 바뀌지 않고, 성공하면 대상의 상태와 그 시각만 바뀐다. */
    private void assertChange(MockHttpServletRequestBuilder request, Account caller, Account target, Outcome expected,
                              String changedStatus) throws Exception {
        var expectedRows = memberships();
        var requestedAt = LocalDateTime.now();

        var result = expect(perform(caller, request), expected);

        var rows = memberships();
        if (expected == Outcome.OK) {
            result.andExpect(jsonPath("$.data").doesNotExist());
            var leftAt = (LocalDateTime) membership(target).get("left_at");
            assertRecordedSince(requestedAt, leftAt);
            expectedRows.stream().filter(row -> target.id().equals(row.get("user_id"))).forEach(row -> {
                row.put("member_status", changedStatus);
                row.put("left_at", leftAt);
            });
        }
        assertThat(rows).isEqualTo(expectedRows);
    }

    /** DB는 마이크로초까지만 저장하므로 그만큼의 차이를 허용한다. */
    private static void assertRecordedSince(LocalDateTime requestedAt, Object recorded) {
        assertThat((LocalDateTime) recorded).isBetween(requestedAt.minusNanos(1_000), LocalDateTime.now().plusNanos(1_000));
    }

    private ResultActions expect(ResultActions result, Outcome expected) throws Exception {
        return result.andExpect(status().is(expected.status)).andExpect(jsonPath("$.code").value(expected.code));
    }

    private ResultActions remove(Account caller, long targetId) throws Exception {
        return perform(caller, removeRequest(studyId, targetId));
    }

    private ResultActions release(Account caller, long targetId) throws Exception {
        return perform(caller, releaseRequest(studyId, targetId));
    }

    private ResultActions removedMembers(Account caller) throws Exception {
        return perform(caller, listRequest(studyId));
    }

    private MockHttpServletRequestBuilder change(boolean removal, Account removed) {
        return removal ? removeRequest(studyId, member.id()) : releaseRequest(studyId, removed.id());
    }

    private static MockHttpServletRequestBuilder removeRequest(long study, long targetId) {
        return delete("/api/studies/{id}/members/{userId}", study, targetId);
    }

    private static MockHttpServletRequestBuilder listRequest(long study) {
        return get("/api/studies/{id}/removed-members", study);
    }

    private static MockHttpServletRequestBuilder releaseRequest(long study, long targetId) {
        return delete("/api/studies/{id}/removed-members/{userId}", study, targetId);
    }

    private ResultActions perform(Account caller, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(user(principal(caller))).with(csrf()));
    }

    private ResultActions write(Account caller, String path, Map<String, ?> body) throws Exception {
        return perform(caller, post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private List<JsonNode> data(ResultActions result) throws Exception {
        var response = expect(result, Outcome.OK).andReturn().getResponse();
        var rows = new ArrayList<JsonNode>();
        json.readTree(response.getContentAsByteArray()).at("/data").forEach(rows::add);
        return rows;
    }

    private LoginUserDetails principal(Account account) {
        return new LoginUserDetails(new LoginAccount(account.id(), account.email(), null, "USER", true));
    }

    private String issueCode() throws Exception {
        var response = write(leader, "/api/studies/" + studyId + "/invite-codes", Map.of())
                .andExpect(status().isCreated()).andReturn().getResponse();
        String code = json.readTree(response.getContentAsByteArray()).at("/data/code").asString();
        codes.add(code);
        return code;
    }

    private ResultActions invite(long study, Account recipient) throws Exception {
        return write(leader, "/api/studies/" + study + "/email-invites", Map.of("email", recipient.email()));
    }

    private String sendInvite(Account recipient) throws Exception {
        clearInvocations(emailSender);
        invite(studyId, recipient).andExpect(status().isCreated());
        var mail = ArgumentCaptor.forClass(EmailMessage.class);
        verify(emailSender).sendEmail(mail.capture());
        var token = Pattern.compile("#token=([A-Za-z0-9_-]{43})").matcher(mail.getValue().htmlBody());
        assertThat(token.find()).isTrue();
        return token.group(1);
    }

    /** 경로에 맞는 새 초대를 발급하고, 참여할 때 쓸 코드나 토큰을 돌려준다. */
    private String issue(InvitePath path, Account recipient) throws Exception {
        return path == InvitePath.SHARED_CODE ? issueCode() : sendInvite(recipient);
    }

    private ResultActions use(InvitePath path, Account account, String invitation) throws Exception {
        return switch (path) {
            case SHARED_CODE -> write(account, "/api/study-invites/join", Map.of("code", invitation));
            case EMAIL_TOKEN -> write(account, "/api/study-invites/email/accept", Map.of("token", invitation));
            case RECEIVED_LIST -> write(account, "/api/study-invites/" + inviteId(invitation) + "/accept", Map.of());
        };
    }

    private long inviteId(String token) {
        return jdbc.queryForObject("select id from study_invites where token_hash=?", Long.class, InviteTokenGenerator.hash(token));
    }

    private List<JsonNode> sentInvites() throws Exception {
        return data(perform(leader, get("/api/studies/{id}/invites", studyId)));
    }

    private List<JsonNode> receivedInvites(Account account) throws Exception {
        return data(perform(account, get("/api/study-invites/received")));
    }

    private Account register(String name) {
        String email = UUID.randomUUID() + "@example.test";
        var account = new Account(registration.registerEmail(email, "{noop}fixture", name), email);
        accounts.add(account);
        return account;
    }

    private long createStudy(Account owner) {
        return studies.create(owner.id(), new StudyCreateIn("강퇴 테스트", "학습", null, Map.of())).id();
    }

    private Account join(long study, Account account, String role) {
        jdbc.update("insert into study_members(study_id,user_id,member_role) values (?,?,?)", study, account.id(), role);
        return account;
    }

    private void delegate(PermissionScope scope) {
        studies.updatePermissions(leader.id(), studyId, new StudyPermissionsUpdateIn(Map.of(StudyAction.REMOVE_STUDY_MEMBER, scope)));
    }

    private void close() {
        studies.close(leader.id(), studyId, 0);
    }

    private void setMembership(Account account, String state) {
        jdbc.update("update study_members set member_status=?,left_at='2026-02-01' where study_id=? and user_id=?",
                state, studyId, account.id());
    }

    private void setAccount(Account account, String state) {
        jdbc.update("update users set status=? where id=?", state, account.id());
    }

    private Account removedAt(long study, String name, String removedAt) {
        var account = join(study, register(name), "MEMBER");
        jdbc.update("update study_members set member_status='REMOVED',left_at=? where study_id=? and user_id=?",
                LocalDateTime.parse(removedAt), study, account.id());
        return account;
    }

    private void addRemovedGuest() {
        jdbc.update("""
                insert into study_guests(study_id,email,password_hash,display_name,email_verified_at)
                values (?,'guest@example.test','{noop}fixture','강퇴된 게스트',now())
                """, studyId);
        jdbc.update("""
                insert into study_members(study_id,guest_id,member_status,left_at)
                select study_id,id,'REMOVED',now() from study_guests where study_id=?
                """, studyId);
    }

    private List<Map<String, Object>> memberships() {
        return jdbc.queryForList("select * from study_members where study_id=? order by id", studyId);
    }

    private Map<String, Object> membership(Account account) {
        return jdbc.queryForMap("select * from study_members where study_id=? and user_id=?", studyId, account.id());
    }

    private List<Map<String, Object>> invites() {
        return jdbc.queryForList("select * from study_invites where study_id=? order by id", studyId);
    }

    private record Account(Long id, String email) {}
}
