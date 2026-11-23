package com.covia.api.studysession;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.covia.api.studysession.SessionInput.*;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class DiscussionService {
    private final SessionAccess access;
    private final JdbcClient db;

    public void ask(long user, long study, long session, Text in) {
        access.discuss(user, study, session);
        db.sql("insert into session_questions(session_id,author_id,content) values (?,?,?)")
                .params(session, user, in.content().strip()).update();
    }

    public void update(long user, long study, long session, long question, QuestionEdit in) {
        access.discuss(user, study, session);
        var current = question(session, question);
        SessionAccess.owner(current.ownerId(), user);
        SessionAccess.version(current.version(), in.version());
        db.sql("update session_questions set content=?,state=?,summary=?,version=version+1 where id=?")
                .params(in.content().strip(), in.state().name(), in.summary(), question).update();
    }

    public void answer(long user, long study, long session, long question, Text in) {
        access.discuss(user, study, session);
        question(session, question);
        db.sql("insert into session_answers(question_id,author_id,content) values (?,?,?)")
                .params(question, user, in.content().strip()).update();
    }

    public void editAnswer(long user, long study, long session, long question, long answer, AnswerEdit in) {
        ownedAnswer(user, study, session, question, answer, in.version());
        db.sql("update session_answers set content=?,version=version+1 where id=?").params(in.content().strip(), answer).update();
    }

    public void removeAnswer(long user, long study, long session, long question, long answer, long version) {
        ownedAnswer(user, study, session, question, answer, version);
        db.sql("delete from session_answers where id=?").param(answer).update();
    }

    private void ownedAnswer(long user, long study, long session, long question, long answer, long version) {
        access.discuss(user, study, session);
        question(session, question);
        var current = db.sql("select author_id as owner_id, version from session_answers where question_id=? and id=?")
                .params(question, answer).query(PreparationService.OwnerVersion.class).optional().orElseThrow(SessionError.MISSING::failure);
        SessionAccess.owner(current.ownerId(), user);
        SessionAccess.version(current.version(), version);
    }

    private PreparationService.OwnerVersion question(long session, long id) {
        return db.sql("select author_id as owner_id, version from session_questions where session_id=? and id=?")
                .params(session, id).query(PreparationService.OwnerVersion.class).optional().orElseThrow(SessionError.MISSING::failure);
    }
}
