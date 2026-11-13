ALTER TABLE workspaces
    ADD COLUMN closed_at DATETIME(6) NULL COMMENT '워크스페이스 운영 종료 시각',
    ADD COLUMN retention_expires_at DATETIME(6) NULL COMMENT '종료 기록 보관 만료 시각',
    ADD INDEX idx_workspace_retention_expires_at (retention_expires_at);
