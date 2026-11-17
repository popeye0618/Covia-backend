-- Check before DDL so removing the archive condition cannot reactivate stored records.
CREATE TEMPORARY TABLE study_archive_removal_check (problem VARCHAR(80) PRIMARY KEY);
INSERT INTO study_archive_removal_check VALUES ('archived study data requires explicit disposition');
INSERT INTO study_archive_removal_check
SELECT 'archived study data requires explicit disposition' FROM studies
WHERE archived_at IS NOT NULL
LIMIT 1;
DROP TEMPORARY TABLE study_archive_removal_check;

ALTER TABLE studies
    DROP CHECK ck_active_study_leader,
    DROP CHECK ck_study_archive_dates,
    DROP INDEX idx_study_retention,
    DROP COLUMN archived_at,
    DROP COLUMN retention_expires_at,
    ADD CONSTRAINT ck_active_study_leader CHECK (deleted_at IS NOT NULL OR leader_user_id IS NOT NULL);

ALTER TABLE study_members DROP COLUMN archive_reader;
