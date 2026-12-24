package com.covia.api.studysession.repository;

import com.covia.api.global.error.BizException;
import com.covia.api.study.api.StudyActivity;
import com.covia.api.studysession.dto.AnswerOut;
import com.covia.api.studysession.dto.CommonTaskOut;
import com.covia.api.studysession.dto.MaterialOut;
import com.covia.api.studysession.dto.PersonalTaskOut;
import com.covia.api.studysession.dto.QuestionOut;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionDetailOut;
import com.covia.api.studysession.dto.SessionHeaderOut;
import com.covia.api.studysession.dto.SessionPlanUpdateIn;
import com.covia.api.studysession.dto.SessionPresentation;
import com.covia.api.studysession.enums.QuestionState;
import com.covia.api.studysession.enums.SessionStatus;
import com.covia.api.studysession.error.SessionErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class StudySessionRepository implements StudyActivity {
    private final JdbcClient db;
    private static final String HEADER = """
            select id, session_no, title, goal, description, scheduled_at, status, recording, version, started_at, ended_at
            from study_sessions
            """;
    private static final String HEADER_BY_ID = HEADER + " where study_id=? and id=?";

    public List<SessionHeaderOut> list(long studyId) {
        return db.sql(HEADER + " where study_id=? order by (status='IN_PROGRESS') desc, session_no")
                .param(studyId).query(SessionHeaderOut.class).list();
    }

    public Optional<Long> findStudyId(long sessionId) {
        return db.sql("select study_id from study_sessions where id=?").param(sessionId).query(Long.class).optional();
    }

    public Optional<SessionStatus> findStatus(long sessionId) {
        return db.sql("select status from study_sessions where id=?").param(sessionId).query(SessionStatus.class).optional();
    }

    public SessionHeaderOut header(long studyId, long sessionId) {
        return db.sql(HEADER_BY_ID).params(studyId, sessionId)
                .query(SessionHeaderOut.class).optional().orElseThrow(SessionErrorCode.MISSING::failure);
    }

    public SessionHeaderOut lockHeader(long studyId, long sessionId) {
        return db.sql(HEADER_BY_ID + " for update").params(studyId, sessionId)
                .query(SessionHeaderOut.class).optional().orElseThrow(SessionErrorCode.MISSING::failure);
    }

    public List<Long> lockLiveSessions(Collection<Long> studyIds) {
        if (studyIds.isEmpty()) {
            return List.of();
        }
        // 스터디 인덱스로 조회하면 정렬 전에 잠길 수 있어 회차 ID 순서로 하나씩 잠근다.
        var ids = db.sql("select id from study_sessions where study_id in (:studies) and live_slot=1 order by id")
                .param("studies", studyIds).query(Long.class).list();
        var locked = new ArrayList<Long>();
        for (long id : ids) {
            db.sql("select id from study_sessions where id=? and live_slot=1 for update")
                    .param(id).query(Long.class).optional().ifPresent(locked::add);
        }
        return locked;
    }

    public boolean isEntryBanned(long sessionId, long userId) {
        // 입장 트랜잭션이 먼저 시작됐더라도 그 뒤에 커밋된 강퇴 기록까지 확인한다.
        return db.sql("select 1 from session_entry_bans where session_id=? and user_id=? for share")
                .params(sessionId, userId).query(Integer.class).optional().isPresent();
    }

    public void banEntry(long sessionId, long userId) {
        db.sql("""
                insert into session_entry_bans(session_id, user_id) values (?, ?)
                on duplicate key update banned_at = session_entry_bans.banned_at
                """).params(sessionId, userId).update();
    }

    @Override
    public void requireNoLiveSession(long studyId) {
        var live = db.sql("select session_no from study_sessions where study_id=? and live_slot=1 for update")
                .param(studyId).query(Integer.class).optional();
        live.ifPresent(number -> {
            throw new BizException(SessionErrorCode.ALREADY_LIVE, number + "회차가 진행 중입니다. 이 회차를 먼저 마쳐주세요.");
        });
    }

    public SessionDetailOut detail(long studyId, long sessionId) {
        var header = header(studyId, sessionId);
        var presentations = db.sql("select presenter_id, topic from session_presentations where session_id=? order by position_no")
                .param(sessionId).query(SessionPresentation.class).list();
        var personal = db.sql("select id, owner_id, created_by, content, version from session_personal_tasks where session_id=? order by id")
                .param(sessionId).query(PersonalTaskOut.class).list();
        var materials = db.sql("select id, task_id, title, url, size_bytes, version from session_materials where session_id=? order by id")
                .param(sessionId).query(MaterialOut.class).list();
        return new SessionDetailOut(header, presentations, commonTasks(sessionId), personal, materials, questions(sessionId));
    }

    private List<CommonTaskOut> commonTasks(long sessionId) {
        var checks = db.sql("""
                select c.task_id, c.user_id from session_task_checks c
                join session_common_tasks t on t.id=c.task_id where t.session_id=? order by c.user_id
                """).param(sessionId).query(rs -> {
                    var byTask = new HashMap<Long,List<Long>>();
                    while (rs.next()) {
                        byTask.computeIfAbsent(rs.getLong("task_id"), ignored -> new ArrayList<>()).add(rs.getLong("user_id"));
                    }
                    return byTask;
                });
        return db.sql("select id, content, activity, version from session_common_tasks where session_id=? order by id")
                .param(sessionId).query((rs, row) -> new CommonTaskOut(rs.getLong("id"), rs.getString("content"),
                        rs.getString("activity"), rs.getLong("version"), checks.getOrDefault(rs.getLong("id"), List.of()))).list();
    }

    public List<QuestionOut> questions(long sessionId) {
        var answers = db.sql("""
                select a.id, a.question_id, a.author_id, a.content, a.version from session_answers a
                join session_questions q on q.id=a.question_id where q.session_id=? order by a.id
                """).param(sessionId).query(AnswerOut.class).list();
        var byQuestion = new HashMap<Long,List<AnswerOut>>();
        answers.forEach(a -> byQuestion.computeIfAbsent(a.questionId(), ignored -> new ArrayList<>()).add(a));
        return db.sql("select id, author_id, content, state, summary, version from session_questions where session_id=? order by id")
                .param(sessionId).query((rs, row) -> new QuestionOut(rs.getLong("id"), rs.getLong("author_id"),
                        rs.getString("content"), QuestionState.valueOf(rs.getString("state")), rs.getString("summary"),
                        rs.getLong("version"), byQuestion.getOrDefault(rs.getLong("id"), List.of()))).list();
    }

    public Optional<CreateRequest> findCreateRequest(long study, long user, UUID key) {
        return db.sql("select id, request_hash from study_sessions where study_id=? and creator_id=? and request_id=?")
                .params(study, user, key.toString()).query(CreateRequest.class).optional();
    }

    public long insert(long study, long user, UUID key, String hash, SessionCreateIn in) {
        int number = db.sql("select coalesce(max(session_no),0)+1 from study_sessions where study_id=?")
                .param(study).query(Integer.class).single();
        db.sql("""
                insert into study_sessions(study_id,session_no,creator_id,request_id,request_hash,title,goal,description,scheduled_at)
                values (?,?,?,?,?,?,?,?,?)
                """).params(study, number, user, key.toString(), hash, in.title().strip(), in.goal().strip(),
                        in.description(), in.scheduledAt()).update();
        return db.sql("select last_insert_id()").query(Long.class).single();
    }

    public void updatePlan(long session, SessionPlanUpdateIn in) {
        db.sql("""
                update study_sessions set title=?,goal=?,description=?,scheduled_at=?,recording=?,version=version+1 where id=?
                """).params(in.title().strip(), in.goal().strip(), in.description(), in.scheduledAt(), in.recording().name(), session).update();
        // 회차 단위로 지우면 행이 없는 구간까지 잠겨, 동시에 저장하는 다른 회차와 교착될 수 있다.
        var positions = db.sql("select position_no from session_presentations where session_id=?")
                .param(session).query(Integer.class).list();
        for (int saved : positions) {
            db.sql("delete from session_presentations where session_id=? and position_no=?").params(session, saved).update();
        }
        int position = 0;
        for (var item : in.presentations()) {
            db.sql("insert into session_presentations(session_id,position_no,presenter_id,topic) values (?,?,?,?)")
                    .params(session, ++position, item.presenterId(), item.topic().strip()).update();
        }
    }

    public void markStarted(long session) {
        db.sql("update study_sessions set status='IN_PROGRESS',started_at=current_timestamp(6),version=version+1 where id=?")
                .param(session).update();
    }

    public void markEnded(long session, String questionsSnapshot) {
        db.sql("""
                update study_sessions set status='ENDED',ended_at=current_timestamp(6),ended_questions=?,version=version+1 where id=?
                """).params(questionsSnapshot, session).update();
    }

    public record CreateRequest(long id, String requestHash) {}
}
