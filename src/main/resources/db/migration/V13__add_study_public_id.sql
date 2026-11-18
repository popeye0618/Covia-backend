ALTER TABLE studies
    ADD COLUMN public_id VARCHAR(32)
        CHARACTER SET ascii
        COLLATE ascii_bin
        NULL;

UPDATE studies
SET public_id = LOWER(HEX(RANDOM_BYTES(16)))
WHERE public_id IS NULL;

ALTER TABLE studies
    MODIFY COLUMN public_id VARCHAR(32)
        CHARACTER SET ascii
        COLLATE ascii_bin
        NOT NULL
        DEFAULT (LOWER(HEX(RANDOM_BYTES(16)))),
    ADD UNIQUE KEY uk_study_public_id (public_id);