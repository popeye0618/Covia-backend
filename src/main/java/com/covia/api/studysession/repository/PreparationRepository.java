package com.covia.api.studysession.repository;

import com.covia.api.studysession.dto.CommonTaskCreateIn;
import com.covia.api.studysession.dto.CommonTaskUpdateIn;
import com.covia.api.studysession.dto.PersonalTaskCreateIn;
import com.covia.api.studysession.error.SessionErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PreparationRepository {
    private final JdbcClient db;

    public boolean hasChecks(long id) {
        return db.sql("select exists(select 1 from session_task_checks where task_id=?)")
                .param(id).query(Boolean.class).single();
    }

    public void resetChecks(long id) {
        db.sql("delete from session_task_checks where task_id=?").param(id).update();
    }

    public void updateCommon(long id, CommonTaskUpdateIn in) {
        db.sql("update session_common_tasks set content=?,activity=?,version=version+1 where id=?")
                .params(in.content().strip(), in.activity(), id).update();
    }

    public void removeCommon(long id) {
        db.sql("delete from session_common_tasks where id=?").param(id).update();
    }

    public void addCheck(long id, long user) {
        db.sql("insert into session_task_checks(task_id,user_id) values (?,?) on duplicate key update task_id=?")
                .params(id, user, id).update();
    }

    public void removeCheck(long id, long user) {
        db.sql("delete from session_task_checks where task_id=? and user_id=?").params(id, user).update();
    }

    public long taskVersion(long session, long id) {
        return db.sql("select version from session_common_tasks where session_id=? and id=?")
                .params(session, id).query(Long.class).optional().orElseThrow(SessionErrorCode.MISSING::failure);
    }

    public void updatePersonal(long id, String content) {
        db.sql("update session_personal_tasks set content=?,version=version+1 where id=?").params(content.strip(), id).update();
    }

    public void removePersonal(long id) {
        db.sql("delete from session_personal_tasks where id=?").param(id).update();
    }

    public OwnerVersion personalOwner(long session, long id) {
        return db.sql("select owner_id, version from session_personal_tasks where session_id=? and id=?")
                .params(session, id).query(OwnerVersion.class).optional().orElseThrow(SessionErrorCode.MISSING::failure);
    }

    public void insertCommon(long session, CommonTaskCreateIn task) {
        db.sql("insert into session_common_tasks(session_id,content,activity) values (?,?,?)")
                .params(session, task.content().strip(), task.activity()).update();
    }

    public void insertPersonal(long session, long user, PersonalTaskCreateIn task) {
        db.sql("insert into session_personal_tasks(session_id,owner_id,created_by,content) values (?,?,?,?)")
                .params(session, task.ownerId() == null ? user : task.ownerId(), user, task.content().strip()).update();
    }
}
