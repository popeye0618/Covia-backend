package com.covia.api.auth.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class WithdrawalSessionCleanupTasks {

    private final JdbcTemplate jdbc;

    public void enqueue(Long userId) {
        jdbc.update("insert into withdrawal_session_cleanup (user_id) values (?)", userId);
    }

    public List<Long> findDue() {
        return jdbc.queryForList("""
                select user_id from withdrawal_session_cleanup
                where next_attempt_at <= current_timestamp(6)
                order by next_attempt_at, user_id limit 100
                """, Long.class);
    }

    public void retryLater(Long userId) {
        jdbc.update("""
                update withdrawal_session_cleanup
                set next_attempt_at = timestampadd(minute, 1, current_timestamp(6))
                where user_id = ?
                """, userId);
    }

    public void complete(Long userId) {
        jdbc.update("delete from withdrawal_session_cleanup where user_id = ?", userId);
    }
}
