package com.covia.api.studysession;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import static com.covia.api.study.enums.StudyAction.*;
import static com.covia.api.studysession.SessionInput.*;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PreparationService {
    private final JdbcClient db;
    private final SessionAccess access;
    private final SessionStore sessions;

    public void addCommon(long user, long study, long session, Common in) {
        access.prepare(user, study, session, SET_COMMON_TASK);
        sessions.insertCommon(session, in);
    }

    public void editCommon(long user, long study, long session, long id, CommonEdit in) {
        access.prepare(user, study, session, SET_COMMON_TASK);
        SessionAccess.version(taskVersion(session, id), in.version());
        boolean checked = db.sql("select exists(select 1 from session_task_checks where task_id=?)")
                .param(id).query(Boolean.class).single();
        if (checked && in.checks() == null) throw SessionError.CHECK_CHOICE.failure();
        if (in.checks() == CheckPolicy.RESET) {
            db.sql("delete from session_task_checks where task_id=?").param(id).update();
        }
        db.sql("update session_common_tasks set content=?,activity=?,version=version+1 where id=?")
                .params(in.content().strip(), in.activity(), id).update();
    }

    public void removeCommon(long user, long study, long session, long id, long version) {
        access.prepare(user, study, session, SET_COMMON_TASK);
        SessionAccess.version(taskVersion(session, id), version);
        db.sql("delete from session_common_tasks where id=?").param(id).update();
    }

    public void check(long user, long study, long session, long id, Check in) {
        access.prepare(user, study, session, null);
        SessionAccess.version(taskVersion(session, id), in.taskVersion());
        if (in.checked()) {
            db.sql("insert into session_task_checks(task_id,user_id) values (?,?) on duplicate key update task_id=?")
                    .params(id, user, id).update();
        } else {
            db.sql("delete from session_task_checks where task_id=? and user_id=?").params(id, user).update();
        }
    }

    long taskVersion(long session, long id) {
        return db.sql("select version from session_common_tasks where session_id=? and id=?")
                .params(session, id).query(Long.class).optional().orElseThrow(SessionError.MISSING::failure);
    }

    public void addPersonal(long user, long study, long session, Personal in) {
        boolean assigned = in.ownerId() != null && in.ownerId() != user;
        var header = access.write(user, study, session, assigned ? List.of(in.ownerId()) : List.of(),
                assigned ? ASSIGN_PERSONAL_TASK : null);
        SessionAccess.preparing(header);
        sessions.insertPersonal(session, user, in);
    }

    public void editPersonal(long user, long study, long session, long id, PersonalEdit in) {
        ownedPersonal(user, study, session, id, in.version());
        db.sql("update session_personal_tasks set content=?,version=version+1 where id=?").params(in.content().strip(), id).update();
    }

    public void removePersonal(long user, long study, long session, long id, long version) {
        ownedPersonal(user, study, session, id, version);
        db.sql("delete from session_personal_tasks where id=?").param(id).update();
    }

    private void ownedPersonal(long user, long study, long session, long id, long version) {
        access.prepare(user, study, session, null);
        var task = db.sql("select owner_id, version from session_personal_tasks where session_id=? and id=?")
                .params(session, id).query(OwnerVersion.class).optional().orElseThrow(SessionError.MISSING::failure);
        SessionAccess.owner(task.ownerId(), user);
        SessionAccess.version(task.version(), version);
    }

    record OwnerVersion(long ownerId, long version) {}
}
