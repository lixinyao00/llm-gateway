CREATE TABLE IF NOT EXISTS sys_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(40) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(10) NOT NULL,
    status VARCHAR(12) NOT NULL,
    quota_limit_micros BIGINT NOT NULL,
    quota_used_micros BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (username)
);

CREATE TABLE IF NOT EXISTS upstream_channel (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    provider VARCHAR(40) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    api_key VARCHAR(2048),
    models VARCHAR(1024) NOT NULL,
    weight INT NOT NULL,
    status VARCHAR(10) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);

CREATE TABLE IF NOT EXISTS virtual_api_key (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    key_name VARCHAR(80) NOT NULL,
    key_prefix VARCHAR(20) NOT NULL,
    key_hash CHAR(64) NOT NULL,
    allowed_models VARCHAR(1024) NOT NULL,
    rpm_limit INT NOT NULL,
    quota_limit_micros BIGINT NOT NULL,
    quota_used_micros BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(10) NOT NULL,
    expires_at DATETIME(6),
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (key_hash),
    INDEX idx_keys_user (user_id)
);

CREATE TABLE IF NOT EXISTS api_call_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id VARCHAR(36) NOT NULL,
    user_id BIGINT NOT NULL,
    key_id BIGINT NOT NULL,
    channel_id BIGINT,
    model VARCHAR(128) NOT NULL,
    prompt_tokens BIGINT NOT NULL,
    cached_tokens BIGINT NOT NULL DEFAULT 0,
    completion_tokens BIGINT NOT NULL,
    cost_micros BIGINT NOT NULL,
    latency_ms BIGINT NOT NULL,
    http_status INT NOT NULL,
    stream_mode BOOLEAN NOT NULL,
    error_msg VARCHAR(256),
    created_at DATETIME(6) NOT NULL,
    UNIQUE (request_id),
    INDEX idx_log_user_created (user_id, created_at),
    INDEX idx_log_key_created (key_id, created_at)
);

CREATE TABLE IF NOT EXISTS quota_ledger (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    request_id VARCHAR(36) NOT NULL,
    user_id BIGINT NOT NULL,
    key_id BIGINT,
    type VARCHAR(10) NOT NULL,
    delta_micros BIGINT NOT NULL,
    balance_after_micros BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (request_id)
);

CREATE TABLE IF NOT EXISTS model_pricing (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    model VARCHAR(128) NOT NULL,
    input_micros_per_million BIGINT NOT NULL,
    cached_input_micros_per_million BIGINT NOT NULL,
    output_micros_per_million BIGINT NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE (model)
);
