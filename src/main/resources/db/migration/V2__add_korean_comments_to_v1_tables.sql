-- Covia Flyway V2 - 이미 적용된 V1 테이블과 컬럼에 한국어 논리명 COMMENT 추가
-- 적용 전제: V1__account_workspace_study.sql이 원본 그대로 이미 성공 적용되어 있음.
-- 해당 ALTER는 논리명 COMMENT만 추가하기 위해 원래 컬럼 타입/NULL/DEFAULT/AUTO_INCREMENT/ON UPDATE/COLLATE를 그대로 재선언합니다.
-- V1 파일은 절대 수정/이름 변경하지 마세요. V1 스키마가 다른 경우 이 SQL을 수정 없이 실행하지 마세요.
-- MySQL 8.0+ / utf8mb4

-- users : 회원
ALTER TABLE `users` COMMENT = '회원';
ALTER TABLE `users`
    MODIFY COLUMN `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '회원 식별자',
    MODIFY COLUMN `display_name` VARCHAR(100) NOT NULL COMMENT '회원 표시 이름',
    MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '회원 상태(ACTIVE, WITHDRAWN 등)',
    MODIFY COLUMN `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '회원 등록 일시',
    MODIFY COLUMN `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '회원 정보 최종 수정 일시',
    MODIFY COLUMN `withdrawn_at` DATETIME(6) NULL COMMENT '회원 탈퇴 일시';

-- auth_identities : 회원 인증 수단
ALTER TABLE `auth_identities` COMMENT = '회원 인증 수단';
ALTER TABLE `auth_identities`
    MODIFY COLUMN `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '인증 수단 식별자',
    MODIFY COLUMN `user_id` BIGINT NOT NULL COMMENT '인증 수단을 연결한 회원 ID',
    MODIFY COLUMN `provider` VARCHAR(30) NOT NULL COMMENT '인증 제공자(EMAIL, GOOGLE 등)',
    MODIFY COLUMN `provider_subject` VARCHAR(255) COLLATE utf8mb4_bin NOT NULL COMMENT '제공자 내 계정 식별값(EMAIL은 이메일 주소)',
    MODIFY COLUMN `password_hash` VARCHAR(255) NULL COMMENT '비밀번호 해시(이메일 인증에서 사용)',
    MODIFY COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '인증 수단 상태',
    MODIFY COLUMN `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '인증 수단 등록 일시',
    MODIFY COLUMN `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '인증 수단 최종 수정 일시',
    MODIFY COLUMN `revoked_at` DATETIME(6) NULL COMMENT '인증 수단 폐기 일시';

-- workspaces : 워크스페이스
ALTER TABLE `workspaces` COMMENT = '워크스페이스';
ALTER TABLE `workspaces`
    MODIFY COLUMN `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '워크스페이스 식별자',
    MODIFY COLUMN `owner_user_id` BIGINT NOT NULL COMMENT '워크스페이스 소유자(운영자) 회원 ID',
    MODIFY COLUMN `personal_owner_user_id` BIGINT NULL COMMENT '개인 공간 소유 회원 ID(조직 공간은 NULL)',
    MODIFY COLUMN `workspace_type` VARCHAR(20) NOT NULL DEFAULT 'PERSONAL' COMMENT '공간 유형(PERSONAL, ORGANIZATION)',
    MODIFY COLUMN `name` VARCHAR(120) NOT NULL COMMENT '워크스페이스 이름',
    MODIFY COLUMN `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '워크스페이스 생성 일시',
    MODIFY COLUMN `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '워크스페이스 수정 일시',
    MODIFY COLUMN `deleted_at` DATETIME(6) NULL COMMENT '워크스페이스 논리 삭제 일시';

-- workspace_members : 워크스페이스 회원
ALTER TABLE `workspace_members` COMMENT = '워크스페이스 회원';
ALTER TABLE `workspace_members`
    MODIFY COLUMN `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '공간 회원 관계 식별자',
    MODIFY COLUMN `workspace_id` BIGINT NOT NULL COMMENT '소속 워크스페이스 ID',
    MODIFY COLUMN `user_id` BIGINT NOT NULL COMMENT '소속 회원 ID',
    MODIFY COLUMN `member_status` VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '워크스페이스 멤버 상태',
    MODIFY COLUMN `joined_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '워크스페이스 가입 일시',
    MODIFY COLUMN `left_at` DATETIME(6) NULL COMMENT '워크스페이스 탈퇴 일시';

-- studies : 스터디
ALTER TABLE `studies` COMMENT = '스터디';
ALTER TABLE `studies`
    MODIFY COLUMN `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '스터디 식별자',
    MODIFY COLUMN `workspace_id` BIGINT NOT NULL COMMENT '스터디 소속 워크스페이스 ID',
    MODIFY COLUMN `created_by_user_id` BIGINT NOT NULL COMMENT '스터디 생성 회원 ID',
    MODIFY COLUMN `title` VARCHAR(120) NOT NULL COMMENT '스터디 이름',
    MODIFY COLUMN `purpose` VARCHAR(255) NOT NULL COMMENT '스터디 학습 목적',
    MODIFY COLUMN `description` TEXT NULL COMMENT '스터디 소개',
    MODIFY COLUMN `create_request_id` CHAR(36) NOT NULL COMMENT '스터디 생성 중복 요청 방지 ID',
    MODIFY COLUMN `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '스터디 생성 일시',
    MODIFY COLUMN `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '스터디 수정 일시',
    MODIFY COLUMN `deleted_at` DATETIME(6) NULL COMMENT '스터디 논리 삭제 일시';

-- study_members : 스터디 참여 회원
ALTER TABLE `study_members` COMMENT = '스터디 참여 회원';
ALTER TABLE `study_members`
    MODIFY COLUMN `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '스터디 회원 관계 식별자',
    MODIFY COLUMN `workspace_id` BIGINT NOT NULL COMMENT '스터디 소속 워크스페이스 ID',
    MODIFY COLUMN `study_id` BIGINT NOT NULL COMMENT '참여 스터디 ID',
    MODIFY COLUMN `user_id` BIGINT NOT NULL COMMENT '참여 회원 ID',
    MODIFY COLUMN `member_status` VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '스터디 참여 상태',
    MODIFY COLUMN `joined_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '스터디 가입 일시',
    MODIFY COLUMN `left_at` DATETIME(6) NULL COMMENT '스터디 탈퇴 일시';

-- study_invites : 스터디 초대 코드
ALTER TABLE `study_invites` COMMENT = '스터디 초대 코드';
ALTER TABLE `study_invites`
    MODIFY COLUMN `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '스터디 초대 코드 식별자',
    MODIFY COLUMN `workspace_id` BIGINT NOT NULL COMMENT '초대 대상 워크스페이스 ID',
    MODIFY COLUMN `study_id` BIGINT NOT NULL COMMENT '초대 대상 스터디 ID',
    MODIFY COLUMN `issued_by_user_id` BIGINT NOT NULL COMMENT '초대 코드 발급 회원 ID',
    MODIFY COLUMN `code_value` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '1회용 스터디 초대 코드',
    MODIFY COLUMN `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '초대 코드 발급 일시',
    MODIFY COLUMN `expires_at` DATETIME(6) NOT NULL COMMENT '초대 코드 만료 예정 일시(발급 후 1시간)',
    MODIFY COLUMN `used_at` DATETIME(6) NULL COMMENT '초대 코드 최초 사용 일시',
    MODIFY COLUMN `used_by_user_id` BIGINT NULL COMMENT '초대 코드를 사용한 회원 ID',
    MODIFY COLUMN `revoked_at` DATETIME(6) NULL COMMENT '초대 코드 폐기 일시';

