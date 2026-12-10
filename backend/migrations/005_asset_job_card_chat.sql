-- Purveyor Migration 005: Asset & Job Card Chat Layer (Operator, Engine Program & Tech/Admin Sync)
-- Slack-style asset-scoped channels (#asset-<asset_id>) and Job Card threads with idempotency & audit metadata

CREATE TABLE IF NOT EXISTS asset_chat_channels (
    channel_id          VARCHAR(96) PRIMARY KEY,
    asset_id            VARCHAR(64) NOT NULL UNIQUE,
    channel_name        VARCHAR(128) NOT NULL,
    site_name           VARCHAR(160) NOT NULL DEFAULT '',
    system_type         VARCHAR(64) NOT NULL DEFAULT 'Water System',
    last_message_at     TIMESTAMPTZ NULL,
    unread_alert_count  INTEGER NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_chat_channels_last_msg
    ON asset_chat_channels (last_message_at DESC);

CREATE TABLE IF NOT EXISTS chat_messages (
    message_id              VARCHAR(64) PRIMARY KEY,
    idempotency_key         VARCHAR(128) NOT NULL UNIQUE,
    channel_id              VARCHAR(96) NOT NULL REFERENCES asset_chat_channels(channel_id),
    asset_id                VARCHAR(64) NOT NULL,
    job_card_id             VARCHAR(64) NULL REFERENCES job_cards(id),
    parent_message_id       VARCHAR(64) NULL REFERENCES chat_messages(message_id),
    sender_type             VARCHAR(24) NOT NULL CHECK (
        sender_type IN ('HUMAN_TECH', 'HUMAN_OPERATOR', 'HUMAN_ADMIN', 'ENGINE_PROGRAM')
    ),
    sender_id               VARCHAR(128) NOT NULL,
    sender_name             VARCHAR(160) NOT NULL,
    sender_role_badge       VARCHAR(24) NOT NULL CHECK (
        sender_role_badge IN ('Tech', 'Operator', 'Admin', 'Engine')
    ),
    message_kind            VARCHAR(32) NOT NULL CHECK (
        message_kind IN (
            'TEXT',
            'PHOTO_NOTE',
            'JOB_CARD_EVENT',
            'VOLUME_CAPTURE_CARD',
            'BACKWASH_OR_HEAD_CARD',
            'FILTER_CHANGE_ALERT',
            'FOLLOW_UP_CALL_CARD',
            'ANOMALY_ALERT'
        )
    ),
    body_text               TEXT NOT NULL DEFAULT '',
    attachment_url          TEXT NULL,
    attachment_local_uri    TEXT NULL,
    structured_payload_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    occurred_at_device      TIMESTAMPTZ NOT NULL,
    monotonic_elapsed_ms    BIGINT NOT NULL DEFAULT 0,
    server_received_at      TIMESTAMPTZ NOT NULL,
    sync_status             VARCHAR(32) NOT NULL DEFAULT 'Synced' CHECK (
        sync_status IN ('Synced', 'Queued_Offline', 'Clock_Skew_Flagged', 'Geo_Mismatch_Flagged')
    )
);

CREATE INDEX IF NOT EXISTS idx_chat_messages_channel_time
    ON chat_messages (channel_id, server_received_at DESC);

CREATE INDEX IF NOT EXISTS idx_chat_messages_job_card_time
    ON chat_messages (job_card_id, server_received_at ASC);

CREATE INDEX IF NOT EXISTS idx_chat_messages_parent
    ON chat_messages (parent_message_id, server_received_at ASC);
