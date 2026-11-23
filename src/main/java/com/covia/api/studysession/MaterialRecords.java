package com.covia.api.studysession;

import com.covia.api.study.api.SessionStudyAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import static com.covia.api.study.enums.StudyAction.*;
import static com.covia.api.studysession.SessionInput.*;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class MaterialRecords {
    private final JdbcClient db;
    private final SessionStudyAccess studies;
    private final SessionAccess access;
    private final SessionStore sessions;
    private final PreparationService tasks;

    record Entry(long id, Long taskId, String title, String objectKey, Long sizeBytes, String contentType, long version) {}
    record Upload(long user, long study, long session, Long task, Long replacing, Long version, String key) {}

    private Entry entry(long session, long id) {
        return db.sql("""
                select id,task_id,title,object_key,size_bytes,content_type,version from session_materials where session_id=? and id=?
                """).params(session, id).query(Entry.class).optional().orElseThrow(SessionError.MISSING::failure);
    }

    @Transactional(readOnly = true)
    public Entry download(long user, long study, long session, long id) {
        studies.detail(user, study);
        sessions.header(study, session);
        var result = entry(session, id);
        if (result.objectKey() == null) throw SessionError.MISSING.failure();
        return result;
    }

    private void authorizeNew(long user, long study, long session, Long task) {
        access.prepare(user, study, session, task == null ? EDIT_SESSION : SET_COMMON_TASK);
        if (task != null) tasks.taskVersion(session, task);
    }

    private Entry authorizeExisting(long user, long study, long session, long id, long version) {
        var membership = studies.lockForSession(user, study, List.of());
        SessionAccess.preparing(sessions.header(study, session));
        var item = entry(session, id);
        SessionAccess.require(membership, item.taskId() == null ? EDIT_SESSION : SET_COMMON_TASK);
        SessionAccess.version(item.version(), version);
        return item;
    }

    public void link(long user, long study, long session, Link in) {
        authorizeNew(user, study, session, in.taskId());
        db.sql("insert into session_materials(session_id,task_id,title,url) values (?,?,?,?)")
                .params(session, in.taskId(), in.title().strip(), url(in.url())).update();
    }

    public void editLink(long user, long study, long session, long id, LinkEdit in) {
        var existing = authorizeExisting(user, study, session, id, in.version());
        if (existing.objectKey() != null) throw SessionError.MISSING.failure();
        db.sql("update session_materials set title=?,url=?,version=version+1 where id=?")
                .params(in.title().strip(), url(in.url()), id).update();
    }

    private static String url(String raw) {
        try {
            var uri = URI.create(raw.strip());
            if (uri.getHost() != null && uri.getUserInfo() == null &&
                    ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) return uri.toString();
        } catch (IllegalArgumentException ignored) { }
        throw SessionError.BAD_LINK.failure();
    }

    private void capacity(long session) {
        long count = db.sql("select count(*) from session_materials where session_id=? and object_key is not null")
                .param(session).query(Long.class).single();
        if (count >= 20) throw SessionError.FILE_LIMIT.failure();
    }

    public Upload reserve(long user, long study, long session, Long task, Long replacing, Long version) {
        if (replacing == null) {
            authorizeNew(user, study, session, task);
            capacity(session);
        } else {
            var old = authorizeExisting(user, study, session, replacing, version);
            if (old.objectKey() == null) throw SessionError.MISSING.failure();
            task = old.taskId();
        }
        String key = "study-materials/" + UUID.randomUUID();
        db.sql("insert into session_file_objects(object_key,not_before) values (?,utc_timestamp(6) + interval 1 hour)")
                .param(key).update();
        return new Upload(user, study, session, task, replacing, version, key);
    }

    public void publish(Upload upload, String name, String type, long bytes) {
        long materialId;
        if (upload.replacing() == null) {
            authorizeNew(upload.user(), upload.study(), upload.session(), upload.task());
            capacity(upload.session());
            db.sql("insert into session_materials(session_id,task_id,title,object_key,size_bytes,content_type) values (?,?,?,?,?,?)")
                    .params(upload.session(), upload.task(), name, upload.key(), bytes, type).update();
            materialId = db.sql("select last_insert_id()").query(Long.class).single();
        } else {
            var old = authorizeExisting(upload.user(), upload.study(), upload.session(), upload.replacing(), upload.version());
            db.sql("update session_file_objects set material_id=null,not_before=utc_timestamp(6) where object_key=?")
                    .param(old.objectKey()).update();
            db.sql("update session_materials set title=?,object_key=?,size_bytes=?,content_type=?,version=version+1 where id=?")
                    .params(name, upload.key(), bytes, type, old.id()).update();
            materialId = old.id();
        }
        int attached = db.sql("""
                update session_file_objects set material_id=?,not_before=utc_timestamp(6)
                where object_key=? and material_id is null and claimed=false
                """).params(materialId, upload.key()).update();
        if (attached != 1) throw SessionError.FILE_UNAVAILABLE.failure();
    }

    public void abandon(String key, boolean storageAttempted) {
        String sql = storageAttempted
                ? "update session_file_objects set not_before=utc_timestamp(6) where object_key=? and material_id is null"
                : "delete from session_file_objects where object_key=? and material_id is null";
        db.sql(sql).param(key).update();
    }

    public void remove(long user, long study, long session, long id, long version) {
        authorizeExisting(user, study, session, id, version);
        db.sql("delete from session_materials where id=?").param(id).update();
    }
}
