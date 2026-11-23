CREATE TABLE study_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    study_id BIGINT NOT NULL,
    session_no INT NOT NULL,
    creator_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    title VARCHAR(120) NOT NULL,
    goal VARCHAR(1000) NOT NULL,
    description TEXT,
    scheduled_at DATETIME(6),
    status VARCHAR(16) NOT NULL DEFAULT 'PREPARING',
    recording VARCHAR(16) NOT NULL DEFAULT 'OFF',
    version BIGINT NOT NULL DEFAULT 0,
    started_at DATETIME(6),
    ended_at DATETIME(6),
    ended_questions JSON,
    live_slot TINYINT GENERATED ALWAYS AS
        (CASE WHEN status = 'IN_PROGRESS' THEN 1 ELSE NULL END) STORED,
    UNIQUE (study_id, session_no),
    UNIQUE (study_id, creator_id, request_id),
    UNIQUE (study_id, live_slot),
    FOREIGN KEY (study_id) REFERENCES studies(id) ON DELETE CASCADE,
    FOREIGN KEY (creator_id) REFERENCES users(id),
    CHECK (status IN ('PREPARING','IN_PROGRESS','ENDED')),
    CHECK (recording IN ('OFF','AUDIO','AUDIO_VIDEO'))
);

CREATE TABLE session_presentations (
    session_id BIGINT NOT NULL,
    position_no INT NOT NULL,
    presenter_id BIGINT NOT NULL,
    topic VARCHAR(255) NOT NULL,
    PRIMARY KEY (session_id, position_no),
    FOREIGN KEY (session_id) REFERENCES study_sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (presenter_id) REFERENCES users(id)
);

CREATE TABLE session_common_tasks (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    content VARCHAR(1000) NOT NULL,
    activity VARCHAR(40),
    version BIGINT NOT NULL DEFAULT 0,
    UNIQUE (session_id, id),
    FOREIGN KEY (session_id) REFERENCES study_sessions(id) ON DELETE CASCADE
);

CREATE TABLE session_task_checks (
    task_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    PRIMARY KEY (task_id, user_id),
    FOREIGN KEY (task_id) REFERENCES session_common_tasks(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id)
);

CREATE TABLE session_personal_tasks (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    owner_id BIGINT NOT NULL,
    created_by BIGINT NOT NULL,
    content VARCHAR(1000) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (session_id) REFERENCES study_sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (owner_id) REFERENCES users(id),
    FOREIGN KEY (created_by) REFERENCES users(id)
);

CREATE TABLE session_questions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    author_id BIGINT NOT NULL,
    content TEXT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    summary TEXT,
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (session_id) REFERENCES study_sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (author_id) REFERENCES users(id),
    CHECK (state IN ('PENDING','RESOLVED','ON_HOLD'))
);

CREATE TABLE session_answers (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    question_id BIGINT NOT NULL,
    author_id BIGINT NOT NULL,
    content TEXT NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (question_id) REFERENCES session_questions(id) ON DELETE CASCADE,
    FOREIGN KEY (author_id) REFERENCES users(id)
);

CREATE TABLE session_materials (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    task_id BIGINT,
    title VARCHAR(255) NOT NULL,
    url VARCHAR(2048),
    object_key VARCHAR(100) UNIQUE,
    size_bytes BIGINT,
    content_type VARCHAR(128),
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (session_id) REFERENCES study_sessions(id) ON DELETE CASCADE,
    FOREIGN KEY (session_id, task_id) REFERENCES session_common_tasks(session_id, id) ON DELETE CASCADE,
    CHECK ((url IS NULL) <> (object_key IS NULL))
);

-- 첨부가 삭제되면 FK가 material_id를 비운다. 회차·스터디 연쇄 삭제도 같은 경로를 따른다.
CREATE TABLE session_file_objects (
    object_key VARCHAR(100) PRIMARY KEY,
    material_id BIGINT UNIQUE,
    not_before DATETIME(6) NOT NULL,
    claimed BOOLEAN NOT NULL DEFAULT FALSE,
    INDEX (material_id, not_before),
    FOREIGN KEY (material_id) REFERENCES session_materials(id) ON DELETE SET NULL
);
