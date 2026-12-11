-- Migration 008: Dashboard Job Card Dispatch, Standalone Job Channels,
-- Transport Range & Upward-Only Consumable Billing Rules, and Realtime Sync Event Log.

-- 1. Extend job_cards for optional asset_id, channel routing, billing config & multi-tech assignment
ALTER TABLE job_cards
    ALTER COLUMN asset_id DROP NOT NULL;

ALTER TABLE job_cards
    ADD COLUMN IF NOT EXISTS channel_id TEXT NULL,
    ADD COLUMN IF NOT EXISTS channel_scope TEXT NOT NULL DEFAULT 'ASSET',
    ADD COLUMN IF NOT EXISTS billing_config_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN IF NOT EXISTS assigned_technicians_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN IF NOT EXISTS scheduled_at TIMESTAMPTZ NULL;

-- 2. Extend asset_chat_channels to support both Asset channels (#asset-<asset_id>)
--    and standalone Job Card channels (#job-<job_card_no>) when asset_id IS NULL.
ALTER TABLE asset_chat_channels
    ALTER COLUMN asset_id DROP NOT NULL;

ALTER TABLE asset_chat_channels
    ADD COLUMN IF NOT EXISTS channel_scope TEXT NOT NULL DEFAULT 'ASSET' CHECK (channel_scope IN ('ASSET', 'JOB_CARD')),
    ADD COLUMN IF NOT EXISTS job_card_id TEXT NULL,
    ADD COLUMN IF NOT EXISTS job_card_no TEXT NULL,
    ADD COLUMN IF NOT EXISTS assigned_members_json JSONB NOT NULL DEFAULT '[]'::jsonb;

CREATE INDEX IF NOT EXISTS idx_chat_channels_scope
    ON asset_chat_channels (channel_scope, job_card_id);

-- 3. Allow chat_messages.asset_id to be NULL for standalone #job-<job_card_no> channels
ALTER TABLE chat_messages
    ALTER COLUMN asset_id DROP NOT NULL;

-- 4. Persistent realtime event log for WebSocket/SSE fanout + mobile reconnect catch-up
CREATE TABLE IF NOT EXISTS realtime_events (
    event_seq                BIGSERIAL PRIMARY KEY,
    event_id                 TEXT NOT NULL UNIQUE,
    event_type               TEXT NOT NULL CHECK (
        event_type IN (
            'JOB_CARD_CREATED',
            'JOB_CARD_ASSIGNED',
            'CHECKLIST_UPDATED',
            'BILLING_RULES_UPDATED',
            'CHANNEL_MESSAGE_CREATED'
        )
    ),
    job_card_id              TEXT NULL,
    asset_id                 TEXT NULL,
    channel_id               TEXT NULL,
    target_technicians_json  JSONB NOT NULL DEFAULT '[]'::jsonb,
    payload_json             JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_realtime_events_seq
    ON realtime_events (event_seq ASC);
CREATE INDEX IF NOT EXISTS idx_realtime_events_job
    ON realtime_events (job_card_id, event_seq ASC);
