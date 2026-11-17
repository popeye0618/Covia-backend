ALTER TABLE studies
    ADD COLUMN operation_mode VARCHAR(20) NOT NULL DEFAULT 'LEADER_LED' COMMENT '스터디 운영 방식',
    ADD COLUMN leader_user_id BIGINT NULL COMMENT '리더형 스터디의 스터디장';

-- 기존 스터디에는 생성 당시 운영자였던 생성자를 초기 스터디장으로 지정한다.
UPDATE studies SET leader_user_id = created_by_user_id WHERE operation_mode = 'LEADER_LED';

ALTER TABLE studies
    ADD CONSTRAINT fk_study_leader FOREIGN KEY (leader_user_id) REFERENCES users(id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_study_operation_mode CHECK (
        (operation_mode = 'LEADER_LED' AND leader_user_id IS NOT NULL)
        OR (operation_mode = 'COLLABORATIVE' AND leader_user_id IS NULL)
    );
