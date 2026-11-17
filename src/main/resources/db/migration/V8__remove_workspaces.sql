-- Run with application writes stopped. A duplicate diagnostic key aborts on the first
-- unresolved condition, before permanent DDL, without requiring CREATE ROUTINE privileges.
CREATE TEMPORARY TABLE study_cutover_check (problem VARCHAR(80) PRIMARY KEY);
INSERT INTO study_cutover_check VALUES ('active study needs a confirmed active leader'), ('archive retention dates need review');
INSERT INTO study_cutover_check
SELECT 'active study needs a confirmed active leader'
FROM studies s
JOIN workspaces w ON w.id = s.workspace_id
LEFT JOIN users u ON u.id = s.leader_user_id
LEFT JOIN study_members m ON m.study_id = s.id AND m.user_id = s.leader_user_id
LEFT JOIN workspace_members wm ON wm.workspace_id = w.id AND wm.user_id = s.leader_user_id
WHERE s.deleted_at IS NULL AND w.deleted_at IS NULL AND w.closed_at IS NULL
  AND (s.leader_user_id IS NULL OR u.status <> 'ACTIVE'
       OR m.id IS NULL OR m.member_status <> 'ACTIVE' OR wm.id IS NULL OR wm.member_status <> 'ACTIVE')
LIMIT 1;
INSERT INTO study_cutover_check
SELECT 'archive retention dates need review' FROM workspaces w
WHERE EXISTS (SELECT 1 FROM studies s WHERE s.workspace_id = w.id)
  AND ((w.closed_at IS NULL AND w.retention_expires_at IS NOT NULL)
    OR (w.closed_at IS NOT NULL AND (w.retention_expires_at IS NULL OR w.retention_expires_at <= w.closed_at)))
LIMIT 1;
DROP TEMPORARY TABLE study_cutover_check;

ALTER TABLE studies
    ADD archived_at DATETIME(6),
    ADD retention_expires_at DATETIME(6),
    ADD INDEX idx_study_retention (retention_expires_at),
    ADD CONSTRAINT fk_study_creator FOREIGN KEY (created_by_user_id) REFERENCES users(id);
ALTER TABLE study_members
    ADD member_role VARCHAR(20) NOT NULL DEFAULT 'MEMBER',
    ADD archive_reader BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_study_member_role CHECK (member_role IN ('MEMBER', 'OPERATOR'));

-- Keep Study IDs, audit timestamps and the original end of the retention period.
UPDATE studies s JOIN workspaces w ON w.id = s.workspace_id
SET s.archived_at = w.closed_at, s.retention_expires_at = w.retention_expires_at,
    s.deleted_at = COALESCE(s.deleted_at, w.deleted_at), s.updated_at = s.updated_at;
UPDATE study_members m
JOIN studies s ON s.id = m.study_id
JOIN workspace_members wm ON wm.workspace_id = m.workspace_id AND wm.user_id = m.user_id
SET m.archive_reader = TRUE
WHERE s.archived_at IS NOT NULL AND s.deleted_at IS NULL
  AND wm.member_status = 'ACTIVE' AND m.member_status = 'ACTIVE'
  AND wm.joined_at <= s.archived_at AND m.joined_at <= s.archived_at;
-- Removing the outer membership check must not restore a former participant's access.
UPDATE study_members m
JOIN studies s ON s.id = m.study_id
JOIN workspace_members wm ON wm.workspace_id = m.workspace_id AND wm.user_id = m.user_id
SET m.member_status = wm.member_status, m.left_at = wm.left_at
WHERE s.archived_at IS NULL AND m.member_status = 'ACTIVE' AND wm.member_status <> 'ACTIVE';

CREATE TABLE study_action_permissions (
    study_id BIGINT NOT NULL,
    action_name VARCHAR(32) NOT NULL,
    allowed_scope VARCHAR(24) NOT NULL,
    PRIMARY KEY (study_id, action_name),
    CONSTRAINT fk_permission_study FOREIGN KEY (study_id) REFERENCES studies(id) ON DELETE CASCADE,
    CONSTRAINT ck_study_action CHECK (action_name IN ('CREATE_SESSION', 'EDIT_SESSION', 'START_SESSION',
        'END_SESSION', 'SET_COMMON_TASK', 'ASSIGN_PERSONAL_TASK', 'REMOVE_STUDY_MEMBER', 'REMOVE_VIDEO_PARTICIPANT')),
    CONSTRAINT ck_study_scope CHECK (allowed_scope IN ('ALL_MEMBERS', 'LEADER_AND_OPERATORS', 'LEADER_ONLY')),
    CONSTRAINT ck_study_removal_scope CHECK (allowed_scope <> 'ALL_MEMBERS'
        OR action_name NOT IN ('REMOVE_STUDY_MEMBER', 'REMOVE_VIDEO_PARTICIPANT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Existing studies keep restricted management rights until their leader changes them.
INSERT INTO study_action_permissions (study_id, action_name, allowed_scope)
SELECT s.id, a.action_name, 'LEADER_ONLY' FROM studies s CROSS JOIN (
    SELECT 'CREATE_SESSION' AS action_name UNION ALL SELECT 'EDIT_SESSION'
    UNION ALL SELECT 'START_SESSION' UNION ALL SELECT 'END_SESSION'
    UNION ALL SELECT 'SET_COMMON_TASK' UNION ALL SELECT 'ASSIGN_PERSONAL_TASK'
    UNION ALL SELECT 'REMOVE_STUDY_MEMBER' UNION ALL SELECT 'REMOVE_VIDEO_PARTICIPANT'
) a;

ALTER TABLE study_invites DROP FOREIGN KEY fk_invite_study,
    ADD CONSTRAINT fk_invite_study_id FOREIGN KEY (study_id) REFERENCES studies(id) ON DELETE CASCADE;
ALTER TABLE study_members DROP FOREIGN KEY fk_sm_workspace_member, DROP FOREIGN KEY fk_sm_study,
    ADD CONSTRAINT fk_member_study_id FOREIGN KEY (study_id) REFERENCES studies(id) ON DELETE CASCADE;
ALTER TABLE studies DROP FOREIGN KEY fk_study_workspace, DROP FOREIGN KEY fk_study_creator_member,
    DROP CHECK ck_study_operation_mode;
ALTER TABLE study_invites DROP INDEX idx_invite_workspace_study, DROP COLUMN workspace_id;
ALTER TABLE study_members DROP INDEX idx_study_member_space_user, DROP INDEX idx_study_member_space_study,
    DROP COLUMN workspace_id;
ALTER TABLE studies DROP INDEX uk_study_workspace_id, DROP INDEX idx_studies_workspace,
    DROP INDEX idx_studies_creator_membership, DROP COLUMN workspace_id, DROP COLUMN operation_mode,
    MODIFY leader_user_id BIGINT NULL COMMENT '현재 스터디장',
    ADD CONSTRAINT ck_active_study_leader CHECK (archived_at IS NOT NULL OR deleted_at IS NOT NULL OR leader_user_id IS NOT NULL),
    ADD CONSTRAINT ck_study_archive_dates CHECK ((archived_at IS NULL AND retention_expires_at IS NULL)
        OR (archived_at IS NOT NULL AND retention_expires_at IS NOT NULL AND retention_expires_at > archived_at));

DROP TABLE workspace_members;
DROP TABLE workspaces;
