package com.covia.api.study;

import com.covia.api.global.util.InviteTokenGenerator;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "COVIA_MIGRATION_TEST_URL", matches = ".+")
class StudyMigrationIntegrationTest {
    @Test
    void migratesStudyDataAndRemovesLegacyArchiveColumns() {
        var source = new DriverManagerDataSource(System.getenv("COVIA_MIGRATION_TEST_URL"),
                System.getenv("DB_USERNAME"), System.getenv("DB_PASSWORD"));
        var db = new JdbcTemplate(source);
        assertThat(db.queryForObject("""
                select count(*) from information_schema.tables where table_schema=database()
                """, Integer.class)).as("migration fixture requires a dedicated empty database").isZero();

        Flyway.configure().dataSource(source).target("3").load().migrate();
        db.update("insert into users(id,display_name) values (1,'장'),(2,'참가자'),(3,'공간 회원'),(4,'늦은 가입'),(5,'강퇴')");
        db.update("""
                insert into workspaces(id,owner_user_id,name)
                values (101,1,'운영 중'),(102,1,'다른 스터디'),(103,1,'삭제'),(104,3,'빈 공간')
                """);
        db.update("""
                insert into workspace_members(workspace_id,user_id,joined_at)
                select w.id,u.id,'2024-01-01' from workspaces w cross join users u
                """);
        db.update("""
                insert into studies(id,workspace_id,created_by_user_id,title,purpose,create_request_id)
                select id,id,1,name,'학습',uuid() from workspaces where id<>104
                """);
        db.update("""
                insert into study_members(workspace_id,study_id,user_id,joined_at)
                select s.workspace_id,s.id,u.id,'2024-02-01' from studies s cross join users u where u.id<>3
                """);
        db.update("""
                insert into study_invites(workspace_id,study_id,issued_by_user_id,code_value,expires_at,used_at,used_by_user_id)
                values(101,101,1,'consumed','2024-03-01','2024-02-28',2)
                """);
        db.update("update workspaces set deleted_at='2025-01-01' where id=103");
        db.update("update workspace_members set member_status='REMOVED',left_at='2024-08-01' where user_id=5");

        Flyway.configure().dataSource(source).target("7").load().migrate();
        db.update("update studies set operation_mode='COLLABORATIVE',leader_user_id=null where id=101");
        var cutover = Flyway.configure().dataSource(source).target("8").load();
        assertThatThrownBy(cutover::migrate).isInstanceOf(FlywayException.class)
                .hasStackTraceContaining("active study needs a confirmed active leader");
        assertThat(db.queryForObject("""
                select count(*) from information_schema.columns where table_schema=database() and column_name='archived_at'
                """, Integer.class)).isZero();

        // 운영자가 확인한 기존 활성 참가자를 지정하는 절차를 재현한다.
        db.update("update studies set operation_mode='LEADER_LED',leader_user_id=1 where id=101");
        cutover.repair();
        cutover.migrate();
        cutover.validate();

        var removal = Flyway.configure().dataSource(source).target("10").load();
        // Detect unexpected retired data before dropping columns that affect visibility.
        db.update("update studies set archived_at='2025-01-01', retention_expires_at='2027-01-01' where id=102");
        assertThatThrownBy(removal::migrate).isInstanceOf(FlywayException.class)
                .hasStackTraceContaining("archived study data requires explicit disposition");
        assertThat(db.queryForObject("select count(*) from studies", Integer.class)).isEqualTo(3);
        db.update("update studies set archived_at=null, retention_expires_at=null where id=102");
        removal.repair();
        removal.migrate();
        removal.validate();

        assertThat(db.queryForList("select id from studies order by id", Long.class)).containsExactly(101L, 102L, 103L);
        assertThat(db.queryForObject("select count(*) from study_members", Integer.class)).isEqualTo(12);
        assertThat(db.queryForObject("select count(*) from studies where id=103 and deleted_at is not null", Integer.class)).isOne();
        assertThat(db.queryForObject("select member_status from study_members where study_id=101 and user_id=5",
                String.class)).isEqualTo("REMOVED");
        assertThat(db.queryForObject("select count(*) from study_members where user_id=3", Integer.class)).isZero();
        assertThat(db.queryForObject("select count(*) from study_action_permissions where allowed_scope='LEADER_ONLY'",
                Integer.class)).isEqualTo(24);
        assertThat(db.queryForObject("""
                select count(*) from study_invites where study_id=101 and code_value='consumed'
                    and used_by_user_id=2 and used_at='2024-02-28'
                """, Integer.class)).isOne();
        assertThat(db.queryForObject("""
                select count(*) from information_schema.tables where table_schema=database()
                    and table_name in ('workspaces','workspace_members')
                """, Integer.class)).isZero();
        assertThat(db.queryForObject("""
                select count(*) from information_schema.columns where table_schema=database()
                    and column_name in ('workspace_id','operation_mode','archived_at','retention_expires_at','archive_reader')
                """, Integer.class)).isZero();
        assertThat(db.queryForObject("select recipient_email from study_invites where code_value='consumed'", String.class)).isNull();
        // 같은 8자리 코드가 만료 후 다시 발급되어도 이전 이력을 보존한다.
        db.update("""
                insert into study_invites(study_id,issued_by_user_id,code_value,recipient_email,expires_at)
                values(101,1,'consumed','invitee@example.test','2027-01-01')
                """);
        assertThat(db.queryForObject("select count(*) from study_invites where code_value='consumed'", Integer.class))
                .isEqualTo(2);
        db.update("""
                insert into study_invites(study_id,issued_by_user_id,code_value,recipient_email,expires_at)
                values(101,1,'ABCD2345','old@example.test','2026-01-01'),
                      (101,1,'ABCD2345','new@example.test','2027-01-01')
                """);
        var emailTokens = Flyway.configure().dataSource(source).target("13").load();
        emailTokens.migrate();
        emailTokens.validate();
        assertThat(db.queryForObject("select token_hash from study_invites where recipient_email='old@example.test'", String.class)).isNull();
        assertThat(db.queryForObject("select token_hash from study_invites where recipient_email='new@example.test'", String.class))
                .isEqualTo(InviteTokenGenerator.hash("ABCD2345"));
        assertThat(db.queryForObject("select year(expires_at) from study_invites where recipient_email='new@example.test'", Integer.class))
                .isEqualTo(2027);
        db.update("""
                insert into study_invites(study_id,issued_by_user_id,token_hash,recipient_email,expires_at)
                values(101,1,?,'fresh@example.test','2027-01-01')
                """, InviteTokenGenerator.hash("new-token"));
        assertThat(db.queryForObject("select code_value from study_invites where recipient_email='fresh@example.test'", String.class)).isNull();

        var before = db.queryForList("select id, token_hash, expires_at, used_at, revoked_at from study_invites order by id");
        var lifecycle = Flyway.configure().dataSource(source).target("14").load();
        lifecycle.migrate();
        lifecycle.validate();
        assertThat(db.queryForList("select id, token_hash, expires_at, used_at, revoked_at from study_invites order by id"))
                .isEqualTo(before);
        assertThat(db.queryForObject("select count(*) from study_invites where leader_version=0", Integer.class))
                .isEqualTo(before.size());
        assertThat(db.queryForList("select id from studies where closed_at is null and deleted_at is null and leader_version=0 order by id",
                Long.class)).containsExactly(101L, 102L);
        assertThat(db.queryForObject("select count(*) from studies where id=103 and deleted_at is not null", Integer.class)).isOne();

        db.update("update studies set closed_at='2026-11-01', leader_version=2 where id=101");
        var studyRows = db.queryForList("select id, leader_user_id, leader_version, closed_at from studies order by id");
        var sessions = Flyway.configure().dataSource(source).target("15").load();
        sessions.migrate();
        sessions.validate();
        assertThat(db.queryForList("select id, leader_user_id, leader_version, closed_at from studies order by id")).isEqualTo(studyRows);
        assertThat(db.queryForObject("select count(*) from study_sessions", Integer.class)).isZero();

        db.update("""
                insert into study_sessions(id, study_id, session_no, creator_id, request_id, request_hash, title, goal)
                values (701, 102, 1, 1, uuid(), repeat('a',64), '기존 회차', '준비')
                """);
        var entryBans = Flyway.configure().dataSource(source).target("16").load();
        entryBans.migrate();
        entryBans.validate();
        assertThat(db.queryForObject("select title from study_sessions where id=701", String.class)).isEqualTo("기존 회차");
        assertThat(db.queryForObject("select count(*) from session_entry_bans", Integer.class)).isZero();

        db.update("update study_sessions set status='IN_PROGRESS', started_at=utc_timestamp(6) where id=701");
        db.update("insert into session_entry_bans(session_id, user_id) values (701, 2)");
        var entrySeats = Flyway.configure().dataSource(source).target("17").load();
        entrySeats.migrate();
        entrySeats.validate();
        assertThat(db.queryForObject("select status from study_sessions where id=701", String.class)).isEqualTo("IN_PROGRESS");
        assertThat(db.queryForObject("select user_id from session_entry_bans where session_id=701", Long.class)).isEqualTo(2L);
        assertThat(db.queryForObject("select count(*) from session_entry_seats", Integer.class)).isZero();

        db.update("""
                insert into session_entry_seats(session_id, seat_no, user_id, device_id, reservation_id, expires_at)
                values (701, 1, 1, uuid(), uuid(), null), (701, 2, 4, uuid(), uuid(), '2026-12-01 01:02:03.456789'),
                       (701, 3, null, null, null, null)
                """);
        var savedSeats = """
                select session_id, seat_no, user_id, device_id, reservation_id, expires_at
                from session_entry_seats order by seat_no
                """;
        var seatsBefore = db.queryForList(savedSeats);
        var connections = Flyway.configure().dataSource(source).target("18").load();
        connections.migrate();
        connections.validate();
        assertThat(db.queryForList(savedSeats)).hasSize(3).isEqualTo(seatsBefore);
        assertThat(db.queryForObject("select count(*) from session_entry_seats where connection_joined_at_ms is null",
                Integer.class)).isEqualTo(3);

        db.update("update session_entry_seats set connection_joined_at_ms=1797987854195 where seat_no=1");
        var connectedSeats = db.queryForList("select * from session_entry_seats order by seat_no");
        var disconnects = Flyway.configure().dataSource(source).target("19").load();
        disconnects.migrate();
        disconnects.validate();
        assertThat(db.queryForList("select * from session_entry_seats order by seat_no")).isEqualTo(connectedSeats);
        assertThat(db.queryForObject("select count(*) from live_disconnect_tasks", Integer.class)).isZero();

        // 같은 회원의 작업은 여러 개일 수 있고, 회원이 없으면 방 삭제다. 시각을 주지 않으면 바로 처리할 때가 된다.
        db.update("insert into live_disconnect_tasks(session_id, user_id) values (701, 1), (701, 1), (701, null)");
        assertThat(db.queryForObject("select count(*) from live_disconnect_tasks where next_attempt_at <= current_timestamp(6)",
                Integer.class)).isEqualTo(3);
        assertThatThrownBy(() -> db.update("insert into live_disconnect_tasks(session_id, user_id) values (701, 999)"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> db.update("insert into live_disconnect_tasks(session_id) values (999)"))
                .isInstanceOf(DataIntegrityViolationException.class);

        var tasksBefore = db.queryForList("select id, session_id, user_id, next_attempt_at from live_disconnect_tasks order by id");
        var reservations = Flyway.configure().dataSource(source).target("20").load();
        reservations.migrate();
        reservations.validate();
        assertThat(db.queryForList("select id, session_id, user_id, next_attempt_at from live_disconnect_tasks order by id"))
                .hasSize(3).isEqualTo(tasksBefore);
        assertThat(db.queryForObject("select count(*) from live_disconnect_tasks where reservation_id is null", Integer.class))
                .isEqualTo(3);
        assertThat(db.queryForList("""
                select column_type, collation_name, is_nullable from information_schema.columns
                where table_schema=database() and column_name='reservation_id'
                    and table_name in ('session_entry_seats','live_disconnect_tasks')
                """)).as("자리 표와 같은 형식").hasSize(2).satisfies(columns ->
                assertThat(columns.getFirst()).isEqualTo(columns.getLast()));
        assertThat(db.queryForObject("""
                select count(*) from information_schema.statistics where table_schema=database()
                    and table_name='live_disconnect_tasks' and column_name='user_id'
                """, Integer.class)).as("외래 키 때문에 생긴 인덱스").isZero();
        db.update("delete from study_sessions where id=701");
        assertThat(db.queryForObject("select count(*) from live_disconnect_tasks", Integer.class)).isZero();
    }
}
