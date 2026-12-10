-- Purveyor Migration 004: Combined Filter-Change Decision, Auto/Manual Head Backwash PRI & Admin Action Prompts
-- Connects Camera-Captured Volume (m3) + Backwash/Regeneration/CIP Recovery (PRI) -> System Admin Prompting & Job Card prep

ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS technology_type VARCHAR(48) NOT NULL DEFAULT 'Sand_Multimedia';
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS head_type VARCHAR(16) NOT NULL DEFAULT 'MANUAL';
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS auto_head_recommended_schedule VARCHAR(24) NULL;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS auto_head_configured_schedule VARCHAR(24) NULL;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS auto_head_last_checked_at TIMESTAMPTZ NULL;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS auto_head_check_interval_days INTEGER NOT NULL DEFAULT 14;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS backwash_cycle_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS last_backwash_at TIMESTAMPTZ NULL;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS latest_pri_score DOUBLE PRECISION NULL;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS recovery_status VARCHAR(32) NOT NULL DEFAULT 'HEALTHY';
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS consecutive_low_recovery_cycles INTEGER NOT NULL DEFAULT 0;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS latest_delta_p_bar DOUBLE PRECISION NULL;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS max_delta_p_bar DOUBLE PRECISION NOT NULL DEFAULT 1.5;
ALTER TABLE asset_filter_units ADD COLUMN IF NOT EXISTS replacement_part_item_code VARCHAR(64) NOT NULL DEFAULT 'PART-FILTER-MEDIA';

CREATE TABLE IF NOT EXISTS filter_maintenance_cycles (
    cycle_id                    VARCHAR(64) PRIMARY KEY,
    unit_id                     VARCHAR(64) NOT NULL REFERENCES asset_filter_units(unit_id),
    asset_id                    VARCHAR(64) NOT NULL,
    cycle_type                  VARCHAR(24) NOT NULL CHECK (
        cycle_type IN ('BACKWASH', 'REGENERATION', 'CIP', 'AUTO_HEAD_CHECK')
    ),
    head_type                   VARCHAR(16) NOT NULL CHECK (head_type IN ('AUTOMATIC', 'MANUAL')),
    pre_flow_m3h                DOUBLE PRECISION NULL,
    post_flow_m3h               DOUBLE PRECISION NULL,
    pre_delta_p_bar             DOUBLE PRECISION NULL,
    post_delta_p_bar            DOUBLE PRECISION NULL,
    pre_turbidity_ntu           DOUBLE PRECISION NULL,
    post_turbidity_ntu          DOUBLE PRECISION NULL,
    pri_score                   DOUBLE PRECISION NULL,
    recovery_status             VARCHAR(32) NOT NULL DEFAULT 'HEALTHY',
    observed_auto_schedule      VARCHAR(24) NULL,
    notes                       TEXT NOT NULL DEFAULT '',
    performed_by                VARCHAR(128) NOT NULL,
    performed_at                TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_filter_maint_unit_time
    ON filter_maintenance_cycles (unit_id, performed_at DESC);

CREATE TABLE IF NOT EXISTS admin_action_prompts (
    prompt_id                   VARCHAR(64) PRIMARY KEY,
    dedup_key                   VARCHAR(160) NOT NULL,
    asset_id                    VARCHAR(64) NOT NULL,
    filter_unit_id              VARCHAR(64) NOT NULL REFERENCES asset_filter_units(unit_id),
    unit_name                   VARCHAR(160) NOT NULL,
    technology_type             VARCHAR(48) NOT NULL,
    head_type                   VARCHAR(16) NOT NULL CHECK (head_type IN ('AUTOMATIC', 'MANUAL')),
    prompt_reason               VARCHAR(48) NOT NULL CHECK (
        prompt_reason IN (
            'FILTER_CHANGE_DUE',
            'FILTER_CHANGE_WARNING',
            'AUTO_HEAD_SETTING_MISMATCH',
            'AUTO_HEAD_CHECK_OVERDUE',
            'METER_OR_FLOW_ANOMALY'
        )
    ),
    decision_action             VARCHAR(48) NOT NULL,
    severity                    VARCHAR(16) NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    status                      VARCHAR(24) NOT NULL DEFAULT 'OPEN' CHECK (
        status IN ('OPEN', 'ACKNOWLEDGED', 'JOB_CARD_CREATED', 'RESOLVED')
    ),
    title                       VARCHAR(200) NOT NULL,
    summary                     TEXT NOT NULL,
    recommended_next_step       TEXT NOT NULL,
    quick_action_type           VARCHAR(48) NOT NULL,
    quick_action_payload_json   JSONB NOT NULL DEFAULT '{}'::jsonb,
    evidence_snapshot_json      JSONB NOT NULL DEFAULT '{}'::jsonb,
    fingerprint_rul_m3          DOUBLE PRECISION NULL,
    fingerprint_rul_days        DOUBLE PRECISION NULL,
    fingerprint_status          VARCHAR(64) NOT NULL DEFAULT '',
    fingerprint_reading_id      VARCHAR(64) NULL,
    linked_job_card_id          VARCHAR(64) NULL REFERENCES job_cards(id),
    occurrence_count            INTEGER NOT NULL DEFAULT 1,
    created_at                  TIMESTAMPTZ NOT NULL,
    updated_at                  TIMESTAMPTZ NOT NULL,
    last_notified_at            TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_admin_prompts_dedup_status
    ON admin_action_prompts (dedup_key, status);

CREATE INDEX IF NOT EXISTS idx_admin_prompts_asset_time
    ON admin_action_prompts (asset_id, updated_at DESC);
