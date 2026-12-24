package com.covia.api.studysession.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class LiveDisconnectTasks {
    private final JdbcClient db;

    public record Task(long id, long sessionId, Long userId, UUID reservationId) {}

    public void enqueueMember(long sessionId, long userId, UUID reservationId) {
        db.sql("insert into live_disconnect_tasks(session_id, user_id, reservation_id) values (?, ?, ?)")
                .params(sessionId, userId, reservationId == null ? null : reservationId.toString()).update();
    }

    public void enqueueRoom(long sessionId) {
        db.sql("insert into live_disconnect_tasks(session_id) values (?)").param(sessionId).update();
    }

    public List<Task> findDue() {
        return db.sql("""
                select id, session_id, user_id, reservation_id from live_disconnect_tasks
                where next_attempt_at <= current_timestamp(6)
                order by next_attempt_at, id limit 100
                """).query((row, index) -> {
                    var reservation = row.getString("reservation_id");
                    return new Task(row.getLong("id"), row.getLong("session_id"), row.getObject("user_id", Long.class),
                            reservation == null ? null : UUID.fromString(reservation));
                }).list();
    }

    public void retryLater(long id) {
        db.sql("""
                update live_disconnect_tasks set next_attempt_at = current_timestamp(6) + interval 10 second
                where id=?
                """).param(id).update();
    }

    public void complete(long id) {
        db.sql("delete from live_disconnect_tasks where id=?").param(id).update();
    }
}
