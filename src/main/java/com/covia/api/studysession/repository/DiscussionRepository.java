package com.covia.api.studysession.repository;

import com.covia.api.studysession.dto.QuestionUpdateIn;
import com.covia.api.studysession.error.SessionErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class DiscussionRepository {
    private final JdbcClient db;

    public void insertQuestion(long session, long user, String content) {
        db.sql("insert into session_questions(session_id,author_id,content) values (?,?,?)")
                .params(session, user, content.strip()).update();
    }

    public void updateQuestion(long question, QuestionUpdateIn in) {
        db.sql("update session_questions set content=?,state=?,summary=?,version=version+1 where id=?")
                .params(in.content().strip(), in.state().name(), in.summary(), question).update();
    }

    public void insertAnswer(long question, long user, String content) {
        db.sql("insert into session_answers(question_id,author_id,content) values (?,?,?)")
                .params(question, user, content.strip()).update();
    }

    public void updateAnswer(long answer, String content) {
        db.sql("update session_answers set content=?,version=version+1 where id=?").params(content.strip(), answer).update();
    }

    public void removeAnswer(long answer) {
        db.sql("delete from session_answers where id=?").param(answer).update();
    }

    public OwnerVersion answerOwner(long question, long answer) {
        return db.sql("select author_id as owner_id, version from session_answers where question_id=? and id=?")
                .params(question, answer).query(OwnerVersion.class).optional().orElseThrow(SessionErrorCode.MISSING::failure);
    }

    public OwnerVersion questionOwner(long session, long id) {
        return db.sql("select author_id as owner_id, version from session_questions where session_id=? and id=?")
                .params(session, id).query(OwnerVersion.class).optional().orElseThrow(SessionErrorCode.MISSING::failure);
    }
}
