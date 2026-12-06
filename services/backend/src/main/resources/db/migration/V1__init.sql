-- V1：第一条纵向链路（用户、档案、训练记录、AI 调用日志）
-- 约束：这套脚本必须同时能在 H2（MySQL 模式）和 MySQL 8 上执行，
-- 所以只用 BIGINT AUTO_INCREMENT / VARCHAR / INT / DECIMAL / DATE / DATETIME / TEXT / BOOLEAN，
-- 不带 ENGINE / CHARSET / COMMENT 子句，不用 JSON 类型；
-- user 是保留字，用户表叫 app_user；表名和列名一律 snake_case。

CREATE TABLE app_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    openid VARCHAR(64),
    display_name VARCHAR(100) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_app_user_openid UNIQUE (openid)
);

CREATE TABLE user_profile (
    user_id BIGINT PRIMARY KEY,
    nickname VARCHAR(100),
    sex VARCHAR(10),
    birth_date DATE,
    goal VARCHAR(20),
    experience_level VARCHAR(20),
    training_days_per_week INT,
    session_length_min INT,
    available_equipment TEXT,
    preferences TEXT,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE injury_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    area VARCHAR(50) NOT NULL,
    description VARCHAR(200) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'history',
    medical_advice VARCHAR(500),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_injury_record_user ON injury_record (user_id);

CREATE TABLE body_metric (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    height_cm DECIMAL(5, 1),
    weight_kg DECIMAL(5, 2),
    body_fat_pct DECIMAL(4, 1),
    measured_on DATE NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_body_metric_user ON body_metric (user_id, measured_on);

CREATE TABLE training_session (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    training_date DATE NOT NULL,
    date_text VARCHAR(30),
    name VARCHAR(100),
    duration_min INT,
    session_rpe DECIMAL(4, 1),
    body_parts TEXT,
    location VARCHAR(100),
    note TEXT,
    soreness TEXT,
    energy INT,
    sleep_hours DECIMAL(4, 1),
    sleep_quality INT,
    feedback_notes TEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_training_session_user_date ON training_session (user_id, training_date);

CREATE TABLE training_exercise (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT NOT NULL,
    order_no INT NOT NULL,
    raw_name VARCHAR(100) NOT NULL,
    exercise_id VARCHAR(64),
    name VARCHAR(100),
    match_id VARCHAR(64),
    match_status VARCHAR(20),
    match_score DECIMAL(4, 2),
    candidates TEXT,
    muscles TEXT,
    caution TEXT,
    note TEXT
);
CREATE INDEX idx_training_exercise_session ON training_exercise (session_id, order_no);

CREATE TABLE training_set (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    exercise_id BIGINT NOT NULL,
    order_no INT NOT NULL,
    weight_kg DECIMAL(6, 2),
    unit_converted BOOLEAN NOT NULL DEFAULT FALSE,
    reps INT,
    rpe DECIMAL(3, 1),
    set_type VARCHAR(20) NOT NULL DEFAULT 'normal',
    duration_sec INT,
    distance_m INT,
    note TEXT
);
CREATE INDEX idx_training_set_exercise ON training_set (exercise_id, order_no);

CREATE TABLE ai_call_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id VARCHAR(64) NOT NULL,
    user_id BIGINT,
    scenario VARCHAR(50),
    step VARCHAR(50),
    model VARCHAR(100),
    tier VARCHAR(20),
    prompt_version VARCHAR(50),
    attempt INT,
    status VARCHAR(20),
    latency_ms INT,
    prompt_tokens INT,
    completion_tokens INT,
    cost_yuan DECIMAL(10, 6),
    error TEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_ai_call_log_request ON ai_call_log (request_id);
