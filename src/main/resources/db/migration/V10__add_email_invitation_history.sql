-- Redis stores live codes; expired codes may be reused without losing invitation history.
ALTER TABLE study_invites
    DROP INDEX uk_invite_code,
    ADD COLUMN recipient_email VARCHAR(255) NULL COMMENT '이메일 초대 수신 주소',
    ADD INDEX idx_invite_code_history (code_value, created_at),
    ADD INDEX idx_invite_recipient_pending (recipient_email, used_at, revoked_at, expires_at);
