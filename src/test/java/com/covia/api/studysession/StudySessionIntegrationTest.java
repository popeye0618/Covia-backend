package com.covia.api.studysession;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.error.BizException;
import com.covia.api.study.dto.*;
import com.covia.api.study.enums.*;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.service.StudyService;
import com.covia.api.user.api.UserRegistration;
import com.covia.api.user.api.login.dto.LoginAccount;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;
import java.util.concurrent.*;
import static com.covia.api.studysession.SessionInput.*;
import static com.covia.api.studysession.SessionView.Status.*;
import static com.covia.api.study.enums.StudyAction.*;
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
    @Autowired PreparationService prep;
    @Autowired DiscussionService discussion;
    @Autowired MaterialRecords materials;
    @Autowired MaterialFiles files;
    @Autowired UserRegistration registration;
    @Autowired WebApplicationContext web;
    @MockitoBean MaterialBucket bucket;
    @MockitoBean ClamScanner scanner;
    private MockMvc mvc;
    private long leader, member, outsider, study;
    private static final Create EMPTY = new Create("첫 회차","목표",null,null,null,null);

    @BeforeEach void fixture() {
        mvc = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        leader = register("장"); member = register("멤버"); outsider = register("외부");
        study = studies.create(leader, new StudyCreateIn("스터디","학습",null,Map.of())).id();
        db.update("insert into study_members(study_id,user_id) values (?,?)",study,member);
    }
    private long register(String name) { return registration.registerEmail(UUID.randomUUID()+"@example.test","{noop}fixture",name); }
    private long create() { return sessions.create(member,study,UUID.randomUUID(),EMPTY).id(); }
    private SessionView.Detail detail(long id) { return sessions.detail(member,study,id); }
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
        for (long id : List.of(leader,member,outsider)) {
            db.update("delete from auth_identities where user_id=?",id);
            db.update("delete from users where id=?",id);
        }
    }

    @Test void creationIsAtomicNumberedAndRetryable() {
        var key = UUID.randomUUID();
        var in = new Create("제목","목표",null,null,List.of(new Common("공통",null)),List.of(new Personal(leader,"배정")));
        var first = sessions.create(member, study, key, in);
        assertThat(sessions.create(member, study, key, in)).isEqualTo(first);
        fails(()->sessions.create(member,study,key,EMPTY),SessionError.REQUEST_REUSED);
        assertThat(detail(first.id()).personalTasks()).singleElement().satisfies(t -> {
            assertThat(t.ownerId()).isEqualTo(leader); assertThat(t.createdBy()).isEqualTo(member);
        });
        restrict(SET_COMMON_TASK);
        fails(()->sessions.create(member,study,UUID.randomUUID(),in),SessionError.DENIED);
        assertThat(sessions.list(member,study)).hasSize(1);
        create();
        assertThat(sessions.list(member,study)).extracting(SessionView.Header::sessionNo).containsExactly(1,2);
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
        fails(()->sessions.detail(leader,anotherStudy,id),SessionError.MISSING);
        studies.leave(member,study);
        mvc.perform(get(path).with(who)).andExpect(status().isNotFound());
    }

    @Test void editingCommonPreparationRequiresExplicitCheckPolicyAndPreservesOwnership() {
        long s=create();
        prep.addCommon(member,study,s,new Common("읽기","읽기"));
        var task=detail(s).commonTasks().getFirst();
        prep.check(member,study,s,task.id(),new Check(true,0L));
        prep.check(leader,study,s,task.id(),new Check(true,0L));
        fails(()->prep.editCommon(leader,study,s,task.id(),new CommonEdit(0L,"바꿈",null,null)),SessionError.CHECK_CHOICE);
        prep.editCommon(member,study,s,task.id(),new CommonEdit(0L,"유지",null,CheckPolicy.KEEP));
        assertThat(detail(s).commonTasks().getFirst().checkedBy()).containsExactlyInAnyOrder(member,leader);
        prep.editCommon(leader,study,s,task.id(),new CommonEdit(1L,"해제",null,CheckPolicy.RESET));
        fails(()->prep.check(member,study,s,task.id(),new Check(true,1L)),SessionError.STALE);
        assertThat(detail(s).commonTasks().getFirst().checkedBy()).isEmpty();
        restrict(ASSIGN_PERSONAL_TASK);
        fails(()->prep.addPersonal(member,study,s,new Personal(leader,"타인")),SessionError.DENIED);
        prep.addPersonal(member,study,s,new Personal(null,"자기 준비"));
        prep.addPersonal(leader,study,s,new Personal(member,"배정"));
        var personal=detail(s).personalTasks().getLast();
        fails(()->prep.removePersonal(leader,study,s,personal.id(),0),SessionError.DENIED);
        prep.editPersonal(member,study,s,personal.id(),new PersonalEdit(0L,"수정"));
        fails(()->prep.editPersonal(member,study,s,personal.id(),new PersonalEdit(0L,"오래된 화면")),SessionError.STALE);
        prep.removePersonal(member,study,s,personal.id(),1);
    }

    @Test void questionsRetainEndSnapshotAndAuthorRights() {
        long s=create();
        sessions.edit(member,study,s,new Plan(0L,"회차","목표",null,null,Recording.AUDIO,
                List.of(new Presentation(member,"발표 B"),new Presentation(leader,"발표 A"))));
        assertThat(detail(s).presentations()).extracting(Presentation::presenterId).containsExactly(member,leader);
        discussion.ask(member,study,s,new Text("처음 질문"));
        long q=detail(s).questions().getFirst().id();
        discussion.answer(leader,study,s,q,new Text("당시 답변"));
        long a=detail(s).questions().getFirst().answers().getFirst().id();
        fails(()->discussion.removeAnswer(member,study,s,q,a,0),SessionError.DENIED);
        fails(()->discussion.update(leader,study,s,q,new QuestionEdit(0L,"처음 질문",QuestionState.RESOLVED,null)),SessionError.DENIED);
        sessions.start(member,study,s);
        fails(()->discussion.answer(member,study,s,q,new Text("화상 전")),SessionError.PHASE);
        fails(()->prep.addPersonal(member,study,s,new Personal(null,"진행 중")),SessionError.PHASE);
        fails(()->studies.close(leader,study,0),SessionError.ALREADY_LIVE);
        restrict(END_SESSION);
        fails(()->sessions.end(member,study,s),SessionError.DENIED);
        var end=sessions.end(leader,study,s);
        discussion.update(member,study,s,q,new QuestionEdit(0L,"지금 질문",QuestionState.RESOLVED,"선택적 요약"));
        discussion.editAnswer(leader,study,s,q,a,new AnswerEdit(0L,"현재 답변"));
        assertThat(sessions.end(leader,study,s).endedAt()).isEqualTo(end.endedAt());
        assertThat(db.queryForObject("select ended_questions from study_sessions where id=?",String.class,s))
                .contains("당시 답변","처음 질문","PENDING").doesNotContain("지금 질문","현재 답변");
        fails(()->sessions.start(leader,study,s),SessionError.PHASE);
        studies.close(leader,study,0);
        assertThat(detail(s).questions().getFirst().state()).isEqualTo(QuestionState.RESOLVED);
        fails(()->discussion.ask(member,study,s,new Text("닫힘")),StudyErrorCode.STUDY_CLOSED);
    }

    @Test void concurrentStartsAndClosureHaveOneWinner() throws Exception {
        long a=create(), b=create();
        var results=race(()->sessions.start(member,study,a),()->sessions.start(leader,study,b));
        assertThat(results).containsExactlyInAnyOrder("OK",SessionError.ALREADY_LIVE.getCode());
        var live=sessions.list(leader,study).getFirst();
        assertThat(live.status()).isEqualTo(IN_PROGRESS);
        sessions.end(leader,study,live.id());
        var next=live.id()==a ? b : a;
        results=race(()->sessions.start(member,study,next),()->studies.close(leader,study,0));
        assertThat(results).contains("OK");
        assertThat(results).containsAnyOf(SessionError.ALREADY_LIVE.getCode(),StudyErrorCode.STUDY_CLOSED.getCode());
        assertThat(studies.detail(member,study).closedAt()!=null && detail(next).session().status()==IN_PROGRESS).isFalse();
    }

    @Test void concurrentCreatesUseDifferentNumbersAndRetriesShareASession() throws Exception {
        UUID key=UUID.randomUUID();
        assertThat(race(()->sessions.create(member,study,key,EMPTY),()->sessions.create(member,study,key,EMPTY))).containsOnly("OK");
        assertThat(race(this::create,()->sessions.create(leader,study,UUID.randomUUID(),EMPTY))).containsOnly("OK");
        assertThat(sessions.list(member,study)).extracting(SessionView.Header::sessionNo).containsExactly(1,2,3);
    }

    @Test void delegatedOperatorsCanCreateAndClosedStudyKeepsDraftsReadOnly() {
        studies.updatePermissions(leader, study, new StudyPermissionsUpdateIn(Map.of(CREATE_SESSION, PermissionScope.LEADER_AND_OPERATORS)));
        fails(this::create,SessionError.DENIED);
        studies.updateMemberRole(leader,study,member,StudyRole.OPERATOR);
        long s=create();
        studies.updateMemberRole(leader,study,member,StudyRole.MEMBER);
        fails(this::create,SessionError.DENIED);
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
        prep.addCommon(member,study,s,new Common("과제",null));
        long task=detail(s).commonTasks().getFirst().id();
        restrict(EDIT_SESSION);
        fails(()->materials.link(member,study,s,new Link(null,"공용","https://example.com")),SessionError.DENIED);
        materials.link(member,study,s,new Link(task,"읽기","https://example.com"));
        fails(()->materials.link(leader,study,s,new Link(null,"잘못된 링크","file:///tmp")),SessionError.BAD_LINK);
        files.upload(member,study,s,task,null,null,file("guide.txt"));
        var resource=detail(s).materials().getLast();
        assertThat(materials.download(member,study,s,resource.id()).sizeBytes()).isEqualTo(5);
        long otherSession=create();
        fails(()->materials.download(member,study,otherSession,resource.id()),SessionError.MISSING);
        fails(()->materials.download(outsider,study,s,resource.id()),StudyErrorCode.STUDY_NOT_FOUND);
        prep.removeCommon(leader,study,s,task,0);
        assertThat(detail(s).materials()).isEmpty();
        files.cleanObjects();
        verify(bucket,atLeastOnce()).delete(anyString());
    }

    @Test void scanFailureQuotaAndFailedFinalizationLeaveNoSharedFiles() {
        long s=create();
        doThrow(SessionError.FILE_UNAVAILABLE.failure()).doNothing().when(scanner).scan(any(MultipartFile.class));
        fails(()->files.upload(member,study,s,null,null,null,file("fail.txt")),SessionError.FILE_UNAVAILABLE);
        assertThat(detail(s).materials()).isEmpty();
        for(int i=0;i<20;i++) files.upload(member,study,s,null,null,null,file("doc"+i+".txt"));
        fails(()->files.upload(member,study,s,null,null,null,file("extra.txt")),SessionError.FILE_LIMIT);
        var old=detail(s).materials().getFirst();
        doAnswer(call->{sessions.start(leader,study,s);return null;}).when(scanner).scan(any());
        fails(()->files.upload(member,study,s,null,old.id(),old.version(),file("replace.txt")),SessionError.PHASE);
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
        doThrow(SessionError.FILE_UNAVAILABLE.failure()).doNothing().when(bucket).delete(newKey);
        db.update("delete from studies where id=?",study);
        files.cleanObjects();
        assertThat(db.queryForObject("select claimed from session_file_objects where object_key=?",Boolean.class,newKey)).isTrue();
        db.update("update session_file_objects set not_before=utc_timestamp(6) where object_key=?",newKey);
        files.cleanObjects();
        verify(bucket,times(2)).delete(newKey);
        assertThat(db.queryForObject("select count(*) from session_file_objects where object_key=?",Integer.class,newKey)).isZero();
    }

    private MockMultipartFile file(String name) {
        return new MockMultipartFile("file",name,"text/plain","hello".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
