-- 입장이 스터디를 잠근 채 이전 회원의 작업을 넣을 때 외래 키가 users 행까지 잠그면 그 회원의 재입장과 교착된다.
ALTER TABLE live_disconnect_tasks
    DROP FOREIGN KEY live_disconnect_tasks_ibfk_2,
    DROP INDEX user_id,
    ADD COLUMN reservation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL;
