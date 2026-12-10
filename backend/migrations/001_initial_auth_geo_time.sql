-- Purveyor Security, Server Time Authority & Geo-Bound Auth Schema
-- Target: PostgreSQL 15+ (compatible with SQLite via repository adapter)

CREATE TABLE IF NOT EXISTS technician_accounts (
    technician_id       VARCHAR(128) PRIMARY KEY,
    username            VARCHAR(128) NOT NULL UNIQUE,
    full_name           VARCHAR(255) NOT NULL,
    password_hash       TEXT NOT NULL,
    role                VARCHAR(64) NOT NULL DEFAULT 'Technician',
    is_active           BOOLEAN NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 1. RegisteredDevice (Technician Device Registry)
CREATE TABLE IF NOT EXISTS registered_devices (
    device_id           VARCHAR(128) PRIMARY KEY,
    device_label        VARCHAR(255) NOT NULL,
    assigned_technician VARCHAR(128) NOT NULL REFERENCES technician_accounts(technician_id),
    platform            VARCHAR(32) NOT NULL DEFAULT 'Android',
    app_version         VARCHAR(64) NOT NULL DEFAULT '1.0.0',
    status              VARCHAR(32) NOT NULL CHECK (status IN ('Pending_Approval', 'Active', 'Revoked', 'Lost_Stolen')),
    registered_at       TIMESTAMPTZ NOT NULL,
    revoked_at          TIMESTAMPTZ NULL,
    revoked_reason      TEXT NULL,
    last_seen_at        TIMESTAMPTZ NULL,
    last_lat            DOUBLE PRECISION NULL,
    last_lng            DOUBLE PRECISION NULL
);

CREATE INDEX IF NOT EXISTS idx_registered_devices_tech_status
    ON registered_devices (assigned_technician, status);

-- 2. AssetQrAccess (Machine QR & Operator/Client Scoping)
CREATE TABLE IF NOT EXISTS asset_qr_access (
    qr_token_id         VARCHAR(128) PRIMARY KEY,
    asset_id            VARCHAR(128) NOT NULL,
    site_name           VARCHAR(255) NOT NULL DEFAULT '',
    site_lat            DOUBLE PRECISION NOT NULL,
    site_lng            DOUBLE PRECISION NOT NULL,
    geofence_radius_m   DOUBLE PRECISION NOT NULL DEFAULT 200.0 CHECK (geofence_radius_m > 0),
    allowed_contacts    JSONB NOT NULL DEFAULT '[]'::jsonb,
    is_active           BOOLEAN NOT NULL DEFAULT TRUE,
    expires_at          TIMESTAMPTZ NULL,
    created_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_qr_access_asset
    ON asset_qr_access (asset_id, is_active);

-- Supporting OTP / Magic Link challenges for QR-scoped Operator/Client auth
CREATE TABLE IF NOT EXISTS qr_otp_challenges (
    challenge_id        VARCHAR(128) PRIMARY KEY,
    qr_token_id         VARCHAR(128) NOT NULL REFERENCES asset_qr_access(qr_token_id),
    asset_id            VARCHAR(128) NOT NULL,
    contact             VARCHAR(255) NOT NULL,
    contact_name        VARCHAR(255) NOT NULL,
    role                VARCHAR(32) NOT NULL CHECK (role IN ('Operator', 'Client_Signer')),
    channel             VARCHAR(32) NOT NULL CHECK (channel IN ('sms', 'email', 'magic_link')),
    otp_hash            TEXT NOT NULL,
    is_consumed         BOOLEAN NOT NULL DEFAULT FALSE,
    attempts            INTEGER NOT NULL DEFAULT 0,
    expires_at          TIMESTAMPTZ NOT NULL,
    server_created_at   TIMESTAMPTZ NOT NULL
);

-- 3. AuthSession & RefreshTokenRecord
CREATE TABLE IF NOT EXISTS auth_sessions (
    session_id          VARCHAR(128) PRIMARY KEY,
    subject_type        VARCHAR(32) NOT NULL CHECK (subject_type IN ('Technician', 'Operator', 'Client_Signer')),
    subject_id          VARCHAR(255) NOT NULL,
    role                VARCHAR(32) NOT NULL CHECK (role IN ('Technician', 'Operator', 'Client_Signer')),
    device_id           VARCHAR(128) NULL REFERENCES registered_devices(device_id),
    scoped_asset_id     VARCHAR(128) NULL,
    bound_lat           DOUBLE PRECISION NULL,
    bound_lng           DOUBLE PRECISION NULL,
    geofence_radius_m   DOUBLE PRECISION NULL,
    last_verified_lat   DOUBLE PRECISION NULL,
    last_verified_lng   DOUBLE PRECISION NULL,
    is_revoked          BOOLEAN NOT NULL DEFAULT FALSE,
    revoked_reason      TEXT NULL,
    expires_at          TIMESTAMPTZ NOT NULL,
    last_refreshed_at   TIMESTAMPTZ NULL,
    server_created_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_tech_requires_device CHECK (
        subject_type <> 'Technician' OR device_id IS NOT NULL
    ),
    CONSTRAINT chk_scoped_requires_asset CHECK (
        subject_type = 'Technician' OR scoped_asset_id IS NOT NULL
    )
);

CREATE INDEX IF NOT EXISTS idx_auth_sessions_device
    ON auth_sessions (device_id) WHERE device_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_auth_sessions_scoped_asset
    ON auth_sessions (scoped_asset_id) WHERE scoped_asset_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS refresh_token_records (
    token_id            VARCHAR(128) PRIMARY KEY,
    token_family_id     VARCHAR(128) NOT NULL,
    session_id          VARCHAR(128) NOT NULL REFERENCES auth_sessions(session_id),
    refresh_token_hash  VARCHAR(128) NOT NULL UNIQUE,
    parent_token_id     VARCHAR(128) NULL REFERENCES refresh_token_records(token_id),
    is_used             BOOLEAN NOT NULL DEFAULT FALSE,
    is_revoked          BOOLEAN NOT NULL DEFAULT FALSE,
    used_at             TIMESTAMPTZ NULL,
    expires_at          TIMESTAMPTZ NOT NULL,
    last_verified_lat   DOUBLE PRECISION NULL,
    last_verified_lng   DOUBLE PRECISION NULL,
    server_created_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family
    ON refresh_token_records (token_family_id);

CREATE INDEX IF NOT EXISTS idx_refresh_tokens_session
    ON refresh_token_records (session_id);

-- 4. TimeAndGeoAuditLog (Immutable Append-Only Audit Trail)
CREATE TABLE IF NOT EXISTS time_and_geo_audit_logs (
    event_id            VARCHAR(128) PRIMARY KEY,
    idempotency_key     VARCHAR(255) NOT NULL UNIQUE,
    session_id          VARCHAR(128) NULL,
    subject_id          VARCHAR(255) NOT NULL,
    role                VARCHAR(64) NOT NULL,
    device_id           VARCHAR(128) NULL,
    asset_id            VARCHAR(128) NULL,
    action_type         VARCHAR(64) NOT NULL CHECK (action_type IN (
        'LOGIN',
        'TOKEN_REFRESH',
        'GEO_MISMATCH',
        'CLOCK_SKEW_FLAGGED',
        'TRAVEL_MILESTONE',
        'TIMER_EVENT',
        'METER_LOG',
        'JOB_CARD_SUBMIT',
        'CLIENT_SIGN_OFF',
        'DEVICE_REVOKED'
    )),
    device_timestamp    TIMESTAMPTZ NULL,
    monotonic_offset_ms BIGINT NULL,
    server_received_at  TIMESTAMPTZ NOT NULL,
    clock_skew_seconds  DOUBLE PRECISION NULL,
    lat                 DOUBLE PRECISION NULL,
    lng                 DOUBLE PRECISION NULL,
    accuracy_m          DOUBLE PRECISION NULL,
    distance_from_site_m DOUBLE PRECISION NULL,
    within_geofence     BOOLEAN NULL,
    is_mock_location    BOOLEAN NOT NULL DEFAULT FALSE,
    verification_status VARCHAR(32) NOT NULL CHECK (verification_status IN ('Verified', 'Flagged_Review', 'Rejected')),
    metadata_json       JSONB NOT NULL DEFAULT '{}'::jsonb
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_session_time
    ON time_and_geo_audit_logs (session_id, server_received_at DESC);

CREATE INDEX IF NOT EXISTS idx_audit_logs_asset_time
    ON time_and_geo_audit_logs (asset_id, server_received_at DESC);

-- Operational sync events store (idempotent offline & online submissions)
CREATE TABLE IF NOT EXISTS operational_events (
    event_id            VARCHAR(128) PRIMARY KEY,
    idempotency_key     VARCHAR(255) NOT NULL UNIQUE,
    session_id          VARCHAR(128) NOT NULL REFERENCES auth_sessions(session_id),
    subject_id          VARCHAR(255) NOT NULL,
    role                VARCHAR(32) NOT NULL,
    device_id           VARCHAR(128) NULL,
    asset_id            VARCHAR(128) NULL,
    action_type         VARCHAR(64) NOT NULL,
    device_timestamp    TIMESTAMPTZ NULL,
    monotonic_offset_ms BIGINT NULL,
    reconstructed_duration_ms BIGINT NULL,
    server_received_at  TIMESTAMPTZ NOT NULL,
    clock_skew_seconds  DOUBLE PRECISION NULL,
    clock_skew_flagged  BOOLEAN NOT NULL DEFAULT FALSE,
    verification_status VARCHAR(32) NOT NULL,
    payload_json        JSONB NOT NULL DEFAULT '{}'::jsonb
);
