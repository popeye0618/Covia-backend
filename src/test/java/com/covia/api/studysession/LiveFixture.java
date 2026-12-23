package com.covia.api.studysession;

import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import com.covia.api.user.api.UserRegistration;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** 화상 통합 테스트가 쓰는 계정·스터디·회차를 만들고 지운다. 스터디는 모두 {@link #leader}가 만든다. */
final class LiveFixture {
    static final String PASSWORD = "fixture";
    private static final AtomicLong LAST_JOINED_AT_MS = new AtomicLong();

    private final JdbcTemplate db;
    private final StudyService studies;
    private final SessionService sessions;
    private final SessionLiveEntryService liveEntry;
    private final UserRegistration registration;
    private final List<Long> accounts = new ArrayList<>();
    final long leader;

    LiveFixture(BeanFactory beans) {
        db = beans.getBean(JdbcTemplate.class);
        studies = beans.getBean(StudyService.class);
        sessions = beans.getBean(SessionService.class);
        liveEntry = beans.getBean(SessionLiveEntryService.class);
        registration = beans.getBean(UserRegistration.class);
        leader = register();
    }

    /** 지금 접속한 시각. 예약의 만료 시각과 비교되므로 실제 시각이며, 이어서 접속하면 항상 더 크다. */
    static long nextJoinedAtMs() {
        return LAST_JOINED_AT_MS.updateAndGet(last -> Math.max(last + 10, System.currentTimeMillis()));
    }

    void clean() {
        db.update("delete from studies where created_by_user_id=?", leader);
        for (long id : accounts) {
            db.update("delete from withdrawal_session_cleanup where user_id=?", id);
            db.update("delete from auth_identities where user_id=?", id);
            db.update("delete from users where id=?", id);
        }
    }

    long register() {
        long id = registration.registerEmail(UUID.randomUUID() + "@example.test", "{noop}" + PASSWORD, "참가자");
        accounts.add(id);
        return id;
    }

    long createStudy() {
        return studies.create(leader, new StudyCreateIn("스터디", "학습", null, Map.of())).id();
    }

    void addToStudy(long study, long user) {
        db.update("insert into study_members(study_id,user_id) values (?,?)", study, user);
    }

    long addMember(long study) {
        long id = register();
        addToStudy(study, id);
        return id;
    }

    long createSession(long study) {
        return sessions.create(leader, study, UUID.randomUUID(),
                new SessionCreateIn("회차", "목표", null, null, null, null)).id();
    }

    long startSession(long study) {
        long id = createSession(study);
        sessions.start(leader, study, id);
        return id;
    }

    /** 새 기기로 자리를 예약한다. */
    UUID reserve(long user, long study, long session) {
        return ((SessionSeatDecision.Reserved) liveEntry.join(
                user, study, session, false, UUID.randomUUID(), null)).reservationId();
    }

    void expireAfterSeconds(long session, long user, int seconds) {
        db.update("""
                update session_entry_seats set expires_at=utc_timestamp(6) + interval ? second
                where session_id=? and user_id=?
                """, seconds, session, user);
    }

    void expireAt(long session, long user, long epochMs) {
        db.update("""
                update session_entry_seats set expires_at=timestamp('1970-01-01') + interval ? microsecond
                where session_id=? and user_id=?
                """, epochMs * 1000, session, user);
    }
}
