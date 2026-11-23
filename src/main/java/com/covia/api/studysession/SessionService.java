package com.covia.api.studysession;

import com.covia.api.study.api.SessionStudyAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import tools.jackson.databind.json.JsonMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import static com.covia.api.studysession.SessionInput.*;
import static com.covia.api.studysession.SessionView.*;
import static com.covia.api.study.enums.StudyAction.*;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class SessionService {
    private final SessionStudyAccess studies;
    private final SessionAccess access;
    private final SessionStore store;
    private final JdbcClient db;
    private final JsonMapper json;
    @Value("${app.study-session.start-enabled}") private boolean startEnabled;

    @Transactional(readOnly = true)
    public List<Header> list(long user, long study) {
        studies.detail(user, study);
        return store.list(study);
    }

    @Transactional(readOnly = true)
    public Detail detail(long user, long study, long session) {
        studies.detail(user, study);
        return store.detail(study, session);
    }

    public Header create(long user, long study, UUID key, Create in) {
        var targets = in.personalTasks().stream().map(Personal::ownerId).filter(Objects::nonNull).distinct().toList();
        var membership = studies.lockForSession(user, study, targets);
        SessionAccess.require(membership, CREATE_SESSION);
        if (!in.commonTasks().isEmpty()) SessionAccess.require(membership, SET_COMMON_TASK);
        if (targets.stream().anyMatch(id -> id != user)) SessionAccess.require(membership, ASSIGN_PERSONAL_TASK);
        String hash = hash(in);
        var previous = db.sql("select id, request_hash from study_sessions where study_id=? and creator_id=? and request_id=?")
                .params(study, user, key.toString()).query(Previous.class).optional();
        if (previous.isPresent()) {
            if (!hash.equals(previous.get().requestHash())) throw SessionError.REQUEST_REUSED.failure();
            return store.header(study, previous.get().id());
        }
        int number = db.sql("select coalesce(max(session_no),0)+1 from study_sessions where study_id=?")
                .param(study).query(Integer.class).single();
        db.sql("""
                insert into study_sessions(study_id,session_no,creator_id,request_id,request_hash,title,goal,description,scheduled_at)
                values (?,?,?,?,?,?,?,?,?)
                """).params(study, number, user, key.toString(), hash, in.title().strip(), in.goal().strip(),
                        in.description(), in.scheduledAt()).update();
        long session = db.sql("select last_insert_id()").query(Long.class).single();
        for (var task : in.commonTasks()) store.insertCommon(session, task);
        for (var task : in.personalTasks()) store.insertPersonal(session, user, task);
        return store.header(study, session);
    }

    public void edit(long user, long study, long session, Plan in) {
        var presenters = in.presentations().stream().map(Presentation::presenterId).distinct().toList();
        var header = access.write(user, study, session, presenters, EDIT_SESSION);
        SessionAccess.preparing(header);
        SessionAccess.version(header.version(), in.version());
        db.sql("""
                update study_sessions set title=?,goal=?,description=?,scheduled_at=?,recording=?,version=version+1 where id=?
                """).params(in.title().strip(), in.goal().strip(), in.description(), in.scheduledAt(), in.recording().name(), session).update();
        db.sql("delete from session_presentations where session_id=?").param(session).update();
        int position = 0;
        for (var item : in.presentations()) {
            db.sql("insert into session_presentations(session_id,position_no,presenter_id,topic) values (?,?,?,?)")
                    .params(session, ++position, item.presenterId(), item.topic().strip()).update();
        }
    }

    public Header start(long user, long study, long session) {
        var header = access.write(user, study, session, List.of(), START_SESSION);
        if (!startEnabled) throw SessionError.START_DISABLED.failure();
        if (header.status() == Status.IN_PROGRESS) return header;
        SessionAccess.preparing(header);
        store.requireNoLiveSession(study);
        db.sql("update study_sessions set status='IN_PROGRESS',started_at=current_timestamp(6),version=version+1 where id=?")
                .param(session).update();
        return store.header(study, session);
    }

    public Header end(long user, long study, long session) {
        var header = access.write(user, study, session, List.of(), END_SESSION);
        if (header.status() == Status.ENDED) return header;
        if (header.status() != Status.IN_PROGRESS) throw SessionError.PHASE.failure();
        db.sql("""
                update study_sessions set status='ENDED',ended_at=current_timestamp(6),ended_questions=?,version=version+1 where id=?
                """).params(json.writeValueAsString(store.questions(session)), session).update();
        return store.header(study, session);
    }

    private record Previous(long id, String requestHash) {}
    private String hash(Create input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(input)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
