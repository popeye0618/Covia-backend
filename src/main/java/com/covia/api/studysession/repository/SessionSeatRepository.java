package com.covia.api.studysession.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class SessionSeatRepository {
    private static final String SEAT_SNAPSHOT = """
            select session_id, user_id, reservation_id, connection_joined_at_ms, expires_at from session_entry_seats
            """;
    private static final RowMapper<SeatSnapshot> SNAPSHOT_MAPPER = (row, index) -> new SeatSnapshot(
            row.getLong("session_id"), row.getLong("user_id"), UUID.fromString(row.getString("reservation_id")),
            row.getObject("connection_joined_at_ms", Long.class), row.getObject("expires_at", LocalDateTime.class));
    private static final String RELEASE_MEMBER = """
            update session_entry_seats
            set user_id=null, device_id=null, reservation_id=null, expires_at=null, connection_joined_at_ms=null
            where session_id=? and user_id=?
            """;
    private final JdbcClient db;

    public record Seat(int seatNo, Long userId, UUID deviceId, UUID reservationId, LocalDateTime expiresAt) {
        public boolean isReservedAt(LocalDateTime now) {
            return userId != null && (expiresAt == null || expiresAt.isAfter(now));
        }
    }

    public record SeatSnapshot(long sessionId, long userId, UUID reservationId, Long joinedAtMs, LocalDateTime expiresAt) {
        public boolean confirmed() {
            return expiresAt == null;
        }

        public RecordedConnection recordedConnection() {
            return new RecordedConnection(confirmed(), joinedAtMs);
        }
    }

    public record RecordedConnection(boolean confirmed, Long joinedAtMs) {
        public boolean confirmedAt(long time) {
            return confirmed && Objects.equals(joinedAtMs, time);
        }

        public boolean blocksUpdate(long incomingMs, boolean sameHold) {
            // 보정이 1ms를 뺀 접속은 목록 조회 전부터 같은 상태로 맡아 둔 경우에만 되살린다.
            long threshold = confirmed || sameHold ? incomingMs : incomingMs - 1;
            return joinedAtMs != null && joinedAtMs >= threshold;
        }
    }

    public List<SeatSnapshot> findConfirmedAndHeld() {
        return db.sql(SEAT_SNAPSHOT + """
                where user_id is not null and (expires_at is null or connection_joined_at_ms is not null)
                """).query(SNAPSHOT_MAPPER).list();
    }

    public List<Seat> lockSeats(long sessionId) {
        // 첫 입장에만 여섯 행이 생성된다. 기존 회차에도 같은 경로를 사용한다.
        db.sql("""
                insert into session_entry_seats(session_id, seat_no)
                values (:id, 1), (:id, 2), (:id, 3), (:id, 4), (:id, 5), (:id, 6)
                on duplicate key update seat_no = session_entry_seats.seat_no
                """).param("id", sessionId).update();
        return db.sql("""
                select seat_no, user_id, device_id, reservation_id, expires_at from session_entry_seats
                where session_id = ? and seat_no between 1 and 6 order by seat_no for update
                """).param(sessionId).query((row, index) -> new Seat(
                row.getInt("seat_no"), row.getObject("user_id", Long.class),
                parseUuid(row.getString("device_id")), parseUuid(row.getString("reservation_id")),
                row.getObject("expires_at", LocalDateTime.class))).list();
    }

    private static UUID parseUuid(String text) {
        return text == null ? null : UUID.fromString(text);
    }

    public Optional<UUID> findReservation(long sessionId, long userId) {
        return findReservation(sessionId, userId, false);
    }

    private Optional<UUID> findReservation(long sessionId, long userId, boolean forUpdate) {
        return db.sql("select reservation_id from session_entry_seats where session_id=? and user_id=?"
                        + (forUpdate ? " for update" : ""))
                .params(sessionId, userId).query(String.class).optional().map(UUID::fromString);
    }

    public LocalDateTime nowUtc() {
        return db.sql("select utc_timestamp(6)").query(LocalDateTime.class).single();
    }

    public void reserve(long sessionId, int seatNo, long userId, UUID deviceId, UUID reservationId,
                        LocalDateTime expiresAt) {
        db.sql("""
                update session_entry_seats
                set user_id=?, device_id=?, reservation_id=?, expires_at=?, connection_joined_at_ms=null
                where session_id=? and seat_no=?
                """).params(userId, deviceId.toString(), reservationId.toString(), expiresAt, sessionId, seatNo).update();
    }

    private boolean lockSession(long sessionId) {
        // 입장·회차 종료와 같은 순서로 회차를 먼저 잠근다. 탈퇴한 회원의 자리도 처리한다.
        return db.sql("select id from study_sessions where id=? for update").param(sessionId)
                .query(Long.class).optional().isPresent();
    }

    public boolean hold(long sessionId, long userId, UUID reservationId, long joinedAtMs) {
        if (!lockSession(sessionId)) {
            return false;
        }
        int held = db.sql("""
                update session_entry_seats set expires_at=utc_timestamp(6) + interval 2 minute, connection_joined_at_ms=?
                where session_id=? and user_id=? and reservation_id=? and expires_at is null
                  and (connection_joined_at_ms is null or connection_joined_at_ms <= ?)
                """).params(joinedAtMs, sessionId, userId, reservationId.toString(), joinedAtMs).update();
        if (held == 1) {
            return true;
        }
        // 종료가 먼저 처리되면 늦은 참가 알림이 예약을 확정하지 못하도록 연결 시각만 남긴다.
        db.sql("""
                update session_entry_seats set connection_joined_at_ms=?
                where session_id=? and user_id=? and reservation_id=? and expires_at is not null
                  and (connection_joined_at_ms is null or connection_joined_at_ms < ?)
                """).params(joinedAtMs, sessionId, userId, reservationId.toString(), joinedAtMs).update();
        return false;
    }

    public boolean holdIfUnchanged(SeatSnapshot seat) {
        if (!lockSession(seat.sessionId())) {
            return false;
        }
        // 잘못된 빈 목록이라면 같은 접속은 다시 확정하되, 더 오래된 접속은 막는다.
        return db.sql("""
                update session_entry_seats
                set expires_at=utc_timestamp(6) + interval 2 minute, connection_joined_at_ms=connection_joined_at_ms - 1
                where session_id=? and user_id=? and reservation_id=? and expires_at is null
                  and connection_joined_at_ms <=> ?
                """).params(seat.sessionId(), seat.userId(), seat.reservationId().toString(), seat.joinedAtMs()).update() == 1;
    }

    public Optional<UUID> releaseMember(long sessionId, long userId) {
        // 회차 잠금을 기다리는 동안 바뀐 예약까지 읽어야 한다.
        var reservation = findReservation(sessionId, userId, true);
        if (reservation.isPresent()) {
            db.sql(RELEASE_MEMBER).params(sessionId, userId).update();
        }
        return reservation;
    }

    public boolean release(long sessionId, long userId, UUID reservationId) {
        return db.sql(RELEASE_MEMBER + " and reservation_id=?")
                .params(sessionId, userId, reservationId.toString()).update() == 1;
    }

    public boolean release(long sessionId, long userId, UUID reservationId, long joinedAtMs) {
        if (!lockSession(sessionId)) {
            return false;
        }
        // 보정으로 맡아 둔 자리에는 1ms 전 접속과 같은 값이 남을 수 있다.
        return db.sql(RELEASE_MEMBER + """
                  and reservation_id=?
                  and (connection_joined_at_ms is null or connection_joined_at_ms < ?
                       or (expires_at is null and connection_joined_at_ms = ?))
                """).params(sessionId, userId, reservationId.toString(), joinedAtMs, joinedAtMs).update() == 1;
    }

    public Optional<RecordedConnection> findRecordedConnection(long sessionId, long userId, UUID reservationId) {
        return findSeat(sessionId, userId, reservationId, false).map(SeatSnapshot::recordedConnection);
    }

    public Optional<SeatSnapshot> reread(SeatSnapshot before) {
        return findSeat(before.sessionId(), before.userId(), before.reservationId(), false);
    }

    private Optional<SeatSnapshot> findSeat(long sessionId, long userId, UUID reservationId, boolean forUpdate) {
        return db.sql(SEAT_SNAPSHOT + " where session_id=? and user_id=? and reservation_id=?" + (forUpdate ? " for update" : ""))
                .params(sessionId, userId, reservationId.toString()).query(SNAPSHOT_MAPPER).optional();
    }

    public boolean confirm(long sessionId, long userId, UUID reservationId, long joinedAtMs, SeatSnapshot heldBefore) {
        var current = findSeat(sessionId, userId, reservationId, true).orElse(null);
        if (current == null) {
            return false;
        }
        var recorded = current.recordedConnection();
        if (recorded.blocksUpdate(joinedAtMs, current.equals(heldBefore))) {
            return recorded.confirmedAt(joinedAtMs);
        }
        var joinedAtUtc = LocalDateTime.ofInstant(Instant.ofEpochMilli(joinedAtMs), ZoneOffset.UTC);
        return db.sql("""
                update session_entry_seats set expires_at=null, connection_joined_at_ms=?
                where session_id=? and user_id=? and reservation_id=?
                  and (expires_at is null or expires_at >= ?)
                """).params(joinedAtMs, sessionId, userId, reservationId.toString(), joinedAtUtc).update() == 1;
    }

    public boolean clear(long sessionId) {
        return db.sql("delete from session_entry_seats where session_id=?").param(sessionId).update() > 0;
    }
}
