ALTER TABLE studies
    DROP INDEX uk_study_create_request,
    DROP COLUMN create_request_id;
