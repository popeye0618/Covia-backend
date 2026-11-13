CREATE TABLE withdrawal_session_cleanup (
    user_id BIGINT NOT NULL PRIMARY KEY,
    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY idx_withdrawal_cleanup_due (next_attempt_at, user_id),
    CONSTRAINT fk_withdrawal_cleanup_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
