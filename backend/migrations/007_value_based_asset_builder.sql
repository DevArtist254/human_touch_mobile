-- Purveyor Value-Based Asset System Builder (Frappe/ERPNext BOM Valuation + Mobile Sync)
-- Migration 007: Asset System Builds, Component BOM Items, Operator Checklists, Build Templates

ALTER TABLE asset_filter_units
    ADD COLUMN IF NOT EXISTS rated_contaminant_load REAL NULL,
    ADD COLUMN IF NOT EXISTS auto_schedule_mode TEXT NULL,
    ADD COLUMN IF NOT EXISTS auto_interval_days INTEGER NULL,
    ADD COLUMN IF NOT EXISTS auto_cycles_per_interval INTEGER NULL,
    ADD COLUMN IF NOT EXISTS operator_check_cadence TEXT NULL;

ALTER TABLE chat_messages
    DROP CONSTRAINT IF EXISTS chat_messages_message_kind_check;

ALTER TABLE chat_messages
    ADD CONSTRAINT chat_messages_message_kind_check CHECK (
        message_kind IN (
            'TEXT',
            'PHOTO_NOTE',
            'JOB_CARD_EVENT',
            'VOLUME_CAPTURE_CARD',
            'BACKWASH_OR_HEAD_CARD',
            'FILTER_CHANGE_ALERT',
            'FOLLOW_UP_CALL_CARD',
            'ANOMALY_ALERT',
            'INVENTORY_REQUEST_CARD',
            'ASSET_COMMISSIONED_CARD'
        )
    );

CREATE TABLE IF NOT EXISTS asset_system_builds (
    build_id                        TEXT PRIMARY KEY,
    build_code                      TEXT NOT NULL UNIQUE,
    asset_id                        TEXT NOT NULL UNIQUE,
    asset_name                      TEXT NOT NULL,
    system_type                     TEXT NOT NULL CHECK (
        system_type IN (
            'RO_Plant',
            'UF_System',
            'Milk_ATM',
            'Borehole_Purifier',
            'Iron_Manganese_Plant',
            'Softener_Plant',
            'Custom'
        )
    ),
    client_name                     TEXT NOT NULL,
    erpnext_customer_id             TEXT NOT NULL,
    site_name                       TEXT NOT NULL,
    site_location                   TEXT NOT NULL DEFAULT '',
    site_lat                        DOUBLE PRECISION NOT NULL,
    site_lng                        DOUBLE PRECISION NOT NULL,
    geofence_radius_m               DOUBLE PRECISION NOT NULL DEFAULT 200.0,
    baseline_meter_reading_m3       DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    baseline_meter_photo_uri        TEXT NULL,
    currency                        TEXT NOT NULL DEFAULT 'KES',
    components_total_value          DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    assembly_and_commissioning_cost DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    total_asset_build_value         DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    assembly_cost_lines_json        JSONB NOT NULL DEFAULT '[]'::jsonb,
    data_sheet_json                 JSONB NOT NULL DEFAULT '{}'::jsonb,
    allowed_contacts_json           JSONB NOT NULL DEFAULT '[]'::jsonb,
    status                          TEXT NOT NULL DEFAULT 'Draft' CHECK (
        status IN ('Draft', 'Commissioned', 'Archived')
    ),
    erpnext_bom_id                  TEXT NULL,
    erpnext_stock_entry_id          TEXT NULL,
    erpnext_asset_id                TEXT NULL,
    qr_token_id                     TEXT NULL,
    chat_channel_id                 TEXT NULL,
    commissioned_by                 TEXT NULL,
    commissioned_at                 TIMESTAMPTZ NULL,
    created_at                      TIMESTAMPTZ NOT NULL,
    updated_at                      TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_system_builds_status
    ON asset_system_builds (status, updated_at DESC);

CREATE TABLE IF NOT EXISTS asset_build_component_items (
    line_id                         TEXT PRIMARY KEY,
    build_id                        TEXT NOT NULL REFERENCES asset_system_builds(build_id) ON DELETE CASCADE,
    sort_order                      INTEGER NOT NULL DEFAULT 0,
    erpnext_item_code               TEXT NOT NULL,
    item_name                       TEXT NOT NULL,
    qty                             DOUBLE PRECISION NOT NULL CHECK (qty > 0),
    uom                             TEXT NOT NULL DEFAULT 'Nos',
    valuation_rate                  DOUBLE PRECISION NOT NULL DEFAULT 0.0 CHECK (valuation_rate >= 0),
    line_value                      DOUBLE PRECISION NOT NULL DEFAULT 0.0 CHECK (line_value >= 0),
    is_filter_consumable            BOOLEAN NOT NULL DEFAULT FALSE,
    technology_type                 TEXT NULL,
    rated_volume_capacity_m3        DOUBLE PRECISION NULL,
    rated_contaminant_load          DOUBLE PRECISION NULL,
    head_type                       TEXT NULL CHECK (head_type IS NULL OR head_type IN ('AUTOMATIC', 'MANUAL')),
    auto_schedule_mode              TEXT NULL CHECK (auto_schedule_mode IS NULL OR auto_schedule_mode IN ('DAILY', 'EVERY_N_DAYS')),
    auto_interval_days              INTEGER NULL,
    auto_cycles_per_interval        INTEGER NULL,
    operator_check_cadence          TEXT NULL CHECK (operator_check_cadence IS NULL OR operator_check_cadence IN ('WEEKLY', 'BI_WEEKLY')),
    backwash_volume_threshold_m3    DOUBLE PRECISION NULL,
    spawned_filter_unit_id          TEXT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_build_components_build
    ON asset_build_component_items (build_id, sort_order ASC);

CREATE TABLE IF NOT EXISTS asset_operator_checklist_items (
    item_id                         TEXT PRIMARY KEY,
    build_id                        TEXT NOT NULL REFERENCES asset_system_builds(build_id) ON DELETE CASCADE,
    asset_id                        TEXT NOT NULL,
    sort_order                      INTEGER NOT NULL DEFAULT 0,
    check_type                      TEXT NOT NULL CHECK (
        check_type IN (
            'CHEMICAL_TANK_LEVEL',
            'CAMERA_METER_CAPTURE',
            'AUTO_HEAD_VERIFICATION',
            'VISUAL_PRESSURE',
            'GENERAL'
        )
    ),
    title                           TEXT NOT NULL,
    instructions                    TEXT NOT NULL DEFAULT '',
    required                        BOOLEAN NOT NULL DEFAULT TRUE,
    chemical_name                   TEXT NULL,
    tank_capacity_liters            DOUBLE PRECISION NULL,
    low_level_alert_pct             DOUBLE PRECISION NULL,
    cadence                         TEXT NOT NULL DEFAULT 'DAILY',
    target_min                      DOUBLE PRECISION NULL,
    target_max                      DOUBLE PRECISION NULL,
    unit_label                      TEXT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_operator_checklist_asset
    ON asset_operator_checklist_items (asset_id, sort_order ASC);

CREATE TABLE IF NOT EXISTS asset_build_templates (
    template_id                     TEXT PRIMARY KEY,
    template_name                   TEXT NOT NULL UNIQUE,
    system_type                     TEXT NOT NULL,
    description                     TEXT NOT NULL DEFAULT '',
    template_payload_json           JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_by                      TEXT NOT NULL DEFAULT 'admin',
    created_at                      TIMESTAMPTZ NOT NULL,
    updated_at                      TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS operator_checklist_submissions (
    submission_id                   TEXT PRIMARY KEY,
    idempotency_key                 TEXT NOT NULL UNIQUE,
    asset_id                        TEXT NOT NULL,
    submitted_by_id                 TEXT NOT NULL,
    submitted_by_role               TEXT NOT NULL,
    responses_json                  JSONB NOT NULL DEFAULT '[]'::jsonb,
    low_chemical_alerts_json        JSONB NOT NULL DEFAULT '[]'::jsonb,
    device_timestamp                TIMESTAMPTZ NOT NULL,
    server_received_at              TIMESTAMPTZ NOT NULL
);
