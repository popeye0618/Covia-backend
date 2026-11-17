ALTER TABLE study_invites
    MODIFY COLUMN code_value VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN token_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '이메일 초대 링크 토큰의 SHA-256 해시';

-- Preserve the most recent legacy email link for each reused code; retain all history rows.
UPDATE study_invites i
JOIN (
    SELECT code_value, MAX(id) AS latest_id
    FROM study_invites
    WHERE recipient_email IS NOT NULL AND code_value IS NOT NULL
    GROUP BY code_value
) latest ON latest.latest_id = i.id
SET i.token_hash = SHA2(i.code_value, 256);

ALTER TABLE study_invites ADD UNIQUE INDEX uk_invite_token_hash (token_hash);
