CREATE TABLE study_guests
(
    id                BIGINT                           NOT NULL AUTO_INCREMENT,
    study_id          BIGINT                           NOT NULL,
    email             VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    password_hash     VARCHAR(255)                     NOT NULL,
    display_name      VARCHAR(100)                     NOT NULL,
    email_verified_at DATETIME(6)                      NOT NULL,
    created_at        DATETIME(6)                      NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

    PRIMARY KEY (id),

    -- 같은 스터디에서는 같은 이메일의 게스트 계정을 중복 생성하지 않는다.
    UNIQUE KEY uk_study_guest_email (study_id, email),

    -- 멤버십에서 게스트의 소속 스터디까지 함께 검증하기 위한 키.
    UNIQUE KEY uk_study_guest_ref (study_id, id),

    CONSTRAINT fk_study_guest_study
        FOREIGN KEY (study_id) REFERENCES studies (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4;

ALTER TABLE study_members
    DROP FOREIGN KEY fk_sm_user,
    MODIFY COLUMN user_id BIGINT NULL,
    ADD COLUMN guest_id BIGINT NULL,

    ADD UNIQUE KEY uk_study_member_guest (study_id, guest_id),

    ADD CONSTRAINT fk_member_user
        FOREIGN KEY (user_id) REFERENCES users (id),

    ADD CONSTRAINT fk_member_guest
        FOREIGN KEY (study_id, guest_id)
            REFERENCES study_guests (study_id, id),

    ADD CONSTRAINT ck_study_member_identity CHECK (
        (user_id IS NOT NULL AND guest_id IS NULL)
            OR
        (user_id IS NULL AND guest_id IS NOT NULL)
        );