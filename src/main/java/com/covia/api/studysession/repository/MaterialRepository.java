package com.covia.api.studysession.repository;

import com.covia.api.studysession.error.SessionErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class MaterialRepository {
    private final JdbcClient db;

    public Entry entry(long session, long id) {
        return db.sql("""
                select id,task_id,title,object_key,size_bytes,content_type,version from session_materials where session_id=? and id=?
                """).params(session, id).query(Entry.class).optional().orElseThrow(SessionErrorCode.MISSING::failure);
    }

    public record Entry(long id, Long taskId, String title, String objectKey, Long sizeBytes, String contentType, long version) {}

    public void insertLink(long session, Long task, String title, String url) {
        db.sql("insert into session_materials(session_id,task_id,title,url) values (?,?,?,?)")
                .params(session, task, title, url).update();
    }

    public void updateLink(long id, String title, String url) {
        db.sql("update session_materials set title=?,url=?,version=version+1 where id=?")
                .params(title, url, id).update();
    }

    public long countFiles(long session) {
        return db.sql("select count(*) from session_materials where session_id=? and object_key is not null")
                .param(session).query(Long.class).single();
    }

    public void reserveObject(String key) {
        db.sql("insert into session_file_objects(object_key,not_before) values (?,utc_timestamp(6) + interval 1 hour)")
                .param(key).update();
    }

    public long insertFile(long session, Long task, String key, String name, String type, long bytes) {
        db.sql("insert into session_materials(session_id,task_id,title,object_key,size_bytes,content_type) values (?,?,?,?,?,?)")
                .params(session, task, name, key, bytes, type).update();
        return db.sql("select last_insert_id()").query(Long.class).single();
    }

    public void retireObject(String key) {
        db.sql("update session_file_objects set material_id=null,not_before=utc_timestamp(6) where object_key=?")
                .param(key).update();
    }

    public void replaceFile(long id, String key, String name, String type, long bytes) {
        db.sql("update session_materials set title=?,object_key=?,size_bytes=?,content_type=?,version=version+1 where id=?")
                .params(name, key, bytes, type, id).update();
    }

    public boolean attachObject(long materialId, String key) {
        return db.sql("""
                update session_file_objects set material_id=?,not_before=utc_timestamp(6)
                where object_key=? and material_id is null and claimed=false
                """).params(materialId, key).update() == 1;
    }

    public void abandon(String key, boolean storageAttempted) {
        String sql = storageAttempted
                ? "update session_file_objects set not_before=utc_timestamp(6) where object_key=? and material_id is null"
                : "delete from session_file_objects where object_key=? and material_id is null";
        db.sql(sql).param(key).update();
    }

    public void remove(long id) {
        db.sql("delete from session_materials where id=?").param(id).update();
    }

    public List<String> pendingObjectKeys() {
        return db.sql("""
                select object_key from session_file_objects where material_id is null and not_before <= utc_timestamp(6)
                order by not_before limit 50
                """)
                .query(String.class).list();
    }

    public boolean claimObject(String key) {
        return db.sql("""
                update session_file_objects set claimed=true,not_before=utc_timestamp(6) + interval 5 minute
                where object_key=? and material_id is null and not_before<=utc_timestamp(6)
                """).param(key).update() == 1;
    }

    public void removeClaimedObject(String key) {
        db.sql("delete from session_file_objects where object_key=? and material_id is null and claimed=true").param(key).update();
    }
}
