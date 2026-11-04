-- Covia ERD v0.2 (2026-11-04) | MySQL 8.0+ | utf8mb4
-- 신규/빈 데이터베이스에 적용. 이미 배포된 v0.1 스키마에 그대로 재실행하지 마세요.
-- 논리 삭제는 주로 deleted_at / 상태 컬럼으로 처리하며 FK는 기본 RESTRICT입니다.
-- 소스: 스터디 화면·기능명세 v0.2 + 사용자 변경 요구사항 (2026-11-04).

-- Flyway migration stage V1

-- users : 회원의 안정적인 식별자와 표시 이름. 탈퇴 시 식별 정보 비식별화.
CREATE TABLE users (
    id BIGINT NOT NULL AUTO_INCREMENT,
    display_name VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    withdrawn_at DATETIME(6) NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- auth_identities : 이메일 로그인 자격정보와 향후 소셜 로그인을 한 회원에 연결.
CREATE TABLE auth_identities (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    provider VARCHAR(30) NOT NULL,
    provider_subject VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
    password_hash VARCHAR(255) NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    revoked_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_auth_provider_subject (provider, provider_subject),
    UNIQUE KEY uk_auth_user_provider (user_id, provider),
    CONSTRAINT fk_auth_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- workspaces : 테넌트 소유 공간. owner_user_id가 해당 공간의 운영자.
CREATE TABLE workspaces (
    id BIGINT NOT NULL AUTO_INCREMENT,
    owner_user_id BIGINT NOT NULL,
    personal_owner_user_id BIGINT NULL,
    workspace_type VARCHAR(20) NOT NULL DEFAULT 'PERSONAL',
    name VARCHAR(120) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    deleted_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_workspace_personal_owner (personal_owner_user_id),
    KEY idx_workspace_owner (owner_user_id, deleted_at),
    CONSTRAINT fk_workspace_owner FOREIGN KEY (owner_user_id) REFERENCES users(id) ON DELETE RESTRICT,
    CONSTRAINT fk_workspace_personal_owner FOREIGN KEY (personal_owner_user_id) REFERENCES users(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- workspace_members : 어떤 사용자에게 어떤 공간의 소속이 있는지 기록.
CREATE TABLE workspace_members (
    id BIGINT NOT NULL AUTO_INCREMENT,
    workspace_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    member_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    joined_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    left_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_workspace_member (workspace_id, user_id),
    KEY idx_workspace_member_user (user_id, member_status, workspace_id),
    CONSTRAINT fk_wm_workspace FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE RESTRICT,
    CONSTRAINT fk_wm_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- studies : 하나의 Workspace 안에 존재하는 스터디. 별도 운영자 역할은 두지 않음.
CREATE TABLE studies (
    id BIGINT NOT NULL AUTO_INCREMENT,
    workspace_id BIGINT NOT NULL,
    created_by_user_id BIGINT NOT NULL,
    title VARCHAR(120) NOT NULL,
    purpose VARCHAR(255) NOT NULL,
    description TEXT NULL,
    create_request_id CHAR(36) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    deleted_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_study_workspace_id (workspace_id, id),
    UNIQUE KEY uk_study_create_request (created_by_user_id, create_request_id),
    KEY idx_studies_workspace (workspace_id, deleted_at, created_at),
    KEY idx_studies_creator_membership (workspace_id, created_by_user_id),
    CONSTRAINT fk_study_workspace FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE RESTRICT,
    CONSTRAINT fk_study_creator_member FOREIGN KEY (workspace_id, created_by_user_id)
        REFERENCES workspace_members(workspace_id, user_id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- study_members : 스터디 참여 이력. 운영 권한은 role이 아니라 Workspace 소유자로 판단.
CREATE TABLE study_members (
    id BIGINT NOT NULL AUTO_INCREMENT,
    workspace_id BIGINT NOT NULL,
    study_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    member_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    joined_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    left_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_study_member (study_id, user_id),
    KEY idx_study_member_user (user_id, member_status, study_id),
    KEY idx_study_member_space_study (workspace_id, study_id),
    KEY idx_study_member_space_user (workspace_id, user_id),
    CONSTRAINT fk_sm_study FOREIGN KEY (workspace_id, study_id)
        REFERENCES studies(workspace_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_sm_workspace_member FOREIGN KEY (workspace_id, user_id)
        REFERENCES workspace_members(workspace_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT fk_sm_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- study_invites : 1시간 유효·1회 사용 스터디 초대 코드. 사용과 만료를 별도로 기록.
CREATE TABLE study_invites (
    id BIGINT NOT NULL AUTO_INCREMENT,
    workspace_id BIGINT NOT NULL,
    study_id BIGINT NOT NULL,
    issued_by_user_id BIGINT NOT NULL,
    code_value VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at DATETIME(6) NOT NULL,
    used_at DATETIME(6) NULL,
    used_by_user_id BIGINT NULL,
    revoked_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_invite_code (code_value),
    KEY idx_invite_study (study_id, created_at),
    KEY idx_invite_workspace_study (workspace_id, study_id),
    KEY idx_invite_issuer (issued_by_user_id),
    KEY idx_invite_used_user (used_by_user_id),
    CONSTRAINT fk_invite_study FOREIGN KEY (workspace_id, study_id)
        REFERENCES studies(workspace_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_invite_issuer FOREIGN KEY (issued_by_user_id) REFERENCES users(id) ON DELETE RESTRICT,
    CONSTRAINT fk_invite_used_user FOREIGN KEY (used_by_user_id) REFERENCES users(id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
