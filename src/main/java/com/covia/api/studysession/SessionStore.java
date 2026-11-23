package com.covia.api.studysession;

import com.covia.api.global.error.BizException;
import com.covia.api.study.api.StudyActivity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import java.util.*;
import static com.covia.api.studysession.SessionView.*;
import static com.covia.api.studysession.SessionInput.*;

@Repository
@RequiredArgsConstructor
public class SessionStore implements StudyActivity {
    private final JdbcClient db;
    private static final String HEADER = """
            select id, session_no, title, goal, description, scheduled_at, status, recording, version, started_at, ended_at
            from study_sessions
            """;

    List<Header> list(long studyId) {
        return db.sql(HEADER + " where study_id=? order by (status='IN_PROGRESS') desc, session_no")
                .param(studyId).query(Header.class).list();
    }

    Header header(long studyId, long sessionId) {
        return db.sql(HEADER + " where study_id=? and id=?").params(studyId, sessionId)
                .query(Header.class).optional().orElseThrow(SessionError.MISSING::failure);
    }

    @Override
    public void requireNoLiveSession(long studyId) {
        var live = db.sql("select session_no from study_sessions where study_id=? and live_slot=1 for update")
                .param(studyId).query(Integer.class).optional();
        live.ifPresent(number -> {
            throw new BizException(SessionError.ALREADY_LIVE, number + "회차가 진행 중입니다. 이 회차를 먼저 마쳐주세요.");
        });
    }

    Detail detail(long studyId, long sessionId) {
        var header = header(studyId, sessionId);
        var presentations = db.sql("select presenter_id, topic from session_presentations where session_id=? order by position_no")
                .param(sessionId).query(Presentation.class).list();
        var personal = db.sql("select id, owner_id, created_by, content, version from session_personal_tasks where session_id=? order by id")
                .param(sessionId).query(PersonalTask.class).list();
        var materials = db.sql("select id, task_id, title, url, size_bytes, version from session_materials where session_id=? order by id")
                .param(sessionId).query(Material.class).list();
        return new Detail(header, presentations, commonTasks(sessionId), personal, materials, questions(sessionId));
    }

    void insertCommon(long session, Common task) {
        db.sql("insert into session_common_tasks(session_id,content,activity) values (?,?,?)")
                .params(session, task.content().strip(), task.activity()).update();
    }

    void insertPersonal(long session, long user, Personal task) {
        db.sql("insert into session_personal_tasks(session_id,owner_id,created_by,content) values (?,?,?,?)")
                .params(session, task.ownerId() == null ? user : task.ownerId(), user, task.content().strip()).update();
    }

    private List<CommonTask> commonTasks(long sessionId) {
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
                .param(sessionId).query((rs, row) -> new CommonTask(rs.getLong("id"), rs.getString("content"),
                        rs.getString("activity"), rs.getLong("version"), checks.getOrDefault(rs.getLong("id"), List.of()))).list();
    }

    List<Question> questions(long sessionId) {
        var answers = db.sql("""
                select a.id, a.question_id, a.author_id, a.content, a.version from session_answers a
                join session_questions q on q.id=a.question_id where q.session_id=? order by a.id
                """).param(sessionId).query(Answer.class).list();
        var byQuestion = new HashMap<Long,List<Answer>>();
        answers.forEach(a -> byQuestion.computeIfAbsent(a.questionId(), ignored -> new ArrayList<>()).add(a));
        return db.sql("select id, author_id, content, state, summary, version from session_questions where session_id=? order by id")
                .param(sessionId).query((rs, row) -> new Question(rs.getLong("id"), rs.getLong("author_id"),
                        rs.getString("content"), QuestionState.valueOf(rs.getString("state")), rs.getString("summary"),
                        rs.getLong("version"), byQuestion.getOrDefault(rs.getLong("id"), List.of()))).list();
    }
}
