package com.covia.api.studysession;

import com.covia.api.auth.dto.WithdrawalIn;
import com.covia.api.auth.service.WithdrawalTemplate;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.dto.StudyInviteCodeIn;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.service.StudyInviteService;
import com.covia.api.study.service.StudyService;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionPlanUpdateIn;
import com.covia.api.studysession.dto.SessionSeatDecision;
import com.covia.api.studysession.enums.RecordingMode;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import com.covia.api.user.api.UserRegistration;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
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
    private final StudyInviteService invites;
    private final WithdrawalTemplate withdrawal;
    private final StringRedisTemplate redis;
    private final String inviteNamespace;
    private final List<Long> accounts = new ArrayList<>();
    private final List<String> inviteCodes = new ArrayList<>();
    final long leader;

    /** 회원이 스스로 스터디를 떠나는 방법. */
    enum Exit { LEAVE, WITHDRAW }

    /** 회원의 끊기 작업. 자리에서 빠진 예약이 없으면 reservationId가 null이다. */
    record Disconnect(Long userId, UUID reservationId) {
    }

    LiveFixture(BeanFactory beans) {
        db = beans.getBean(JdbcTemplate.class);
        studies = beans.getBean(StudyService.class);
        sessions = beans.getBean(SessionService.class);
        liveEntry = beans.getBean(SessionLiveEntryService.class);
        registration = beans.getBean(UserRegistration.class);
        invites = beans.getBean(StudyInviteService.class);
        withdrawal = beans.getBean(WithdrawalTemplate.class);
        redis = beans.getBean(StringRedisTemplate.class);
        inviteNamespace = beans.getBean(Environment.class).getRequiredProperty("app.study-invite.namespace");
        leader = register();
    }

    /** 지금 접속한 시각. 예약의 만료 시각과 비교되므로 실제 시각이며, 이어서 접속하면 항상 더 크다. */
    static long nextJoinedAtMs() {
        return LAST_JOINED_AT_MS.updateAndGet(last -> Math.max(last + 10, System.currentTimeMillis()));
    }

    void clean() {
        for (String code : inviteCodes) {
            redis.delete(inviteNamespace + ":code:" + code);
        }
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

    /** 스터디장이 지금 발급한 공유 코드. */
    StudyInviteCodeIn issueCode(long study) {
        String code = invites.createCode(leader, study).code();
        inviteCodes.add(code);
        return new StudyInviteCodeIn(code);
    }

    /** 운영자나 다음 스터디장으로 만든다. */
    void promote(long user, long study, StudyRole role) {
        if (role == StudyRole.LEADER) {
            studies.transferLeadership(leader, study, user, 0);
        } else {
            studies.updateMemberRole(leader, study, user, role);
        }
    }

    void exit(long user, long study, Exit exit) {
        switch (exit) {
            case LEAVE -> studies.leave(user, study);
            case WITHDRAW -> withdrawal.execute(user, new WithdrawalIn(PASSWORD));
        }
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

    /** 녹음에 동의해야 입장할 수 있는 회차. */
    long startRecordedSession(long study) {
        long id = createSession(study);
        sessions.edit(leader, study, id, new SessionPlanUpdateIn(0L, "회차", "목표", null, null,
                RecordingMode.AUDIO, List.of()));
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

    List<Long> seatedIn(long session) {
        return db.queryForList("""
                select user_id from session_entry_seats where session_id=? and user_id is not null order by seat_no
                """, Long.class, session);
    }

    /** 끊기 작업의 대상 회원. 방 삭제 작업은 null이다. */
    List<Long> tasksOf(long session) {
        return db.queryForList("select user_id from live_disconnect_tasks where session_id=? order by id", Long.class, session);
    }

    /** 남긴 순서대로, 끊기 작업의 대상 회원과 자리에서 빠진 예약. */
    List<Disconnect> disconnectsOf(long session) {
        return db.query("select user_id, reservation_id from live_disconnect_tasks where session_id=? order by id",
                (row, index) -> {
                    var reservation = row.getString("reservation_id");
                    return new Disconnect(row.getObject("user_id", Long.class),
                            reservation == null ? null : UUID.fromString(reservation));
                }, session);
    }

    /** 준비하며 입장할 때 생긴 작업을 지워, 확인하려는 동작이 남긴 작업만 보이게 한다. */
    void clearTasks(long session) {
        db.update("delete from live_disconnect_tasks where session_id=?", session);
    }
}
