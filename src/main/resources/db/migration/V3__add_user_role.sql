-- 서비스 전체 역할. 기존 회원과 신규 회원의 기본 역할은 USER.
ALTER TABLE `users`
    ADD COLUMN `role` VARCHAR(20) NOT NULL DEFAULT 'USER'
    COMMENT '서비스 역할(USER, ADMIN)';
