ALTER TABLE studies
    ADD COLUMN closed_at DATETIME(6) NULL COMMENT '스터디 종료 시각',
    ADD COLUMN leader_version BIGINT NOT NULL DEFAULT 0 COMMENT '스터디장 승계 횟수';

ALTER TABLE study_invites
    ADD COLUMN leader_version BIGINT NOT NULL DEFAULT 0 COMMENT '초대 발급 당시 스터디장 버전';
