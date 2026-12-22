CREATE TABLE session_entry_seats (
    session_id BIGINT NOT NULL,
    seat_no TINYINT NOT NULL,
    user_id BIGINT NULL,
    device_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reservation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    expires_at DATETIME(6) NULL COMMENT '입장 예약 만료 시각(UTC). 연결이 확정된 자리에는 만료 시각이 없다.',
    PRIMARY KEY (session_id, seat_no),
    UNIQUE (session_id, user_id),
    CHECK (seat_no BETWEEN 1 AND 6),
    CHECK ((user_id IS NULL AND device_id IS NULL AND reservation_id IS NULL AND expires_at IS NULL)
        OR (user_id IS NOT NULL AND device_id IS NOT NULL AND reservation_id IS NOT NULL)),
    FOREIGN KEY (session_id) REFERENCES study_sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id)
);
