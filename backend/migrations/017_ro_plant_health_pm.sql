-- 017: 1000 LPH RO Plant Health, Consumable RUL, Shift Readings, PM-01..18 & Major Service History

CREATE TABLE IF NOT EXISTS ro_plant_health_state (
    asset_id                            TEXT PRIMARY KEY,
    site_name                           TEXT NOT NULL DEFAULT 'Demo plant',
    rated_capacity_lph                  DOUBLE PRECISION NOT NULL DEFAULT 1000.0,
    latest_product_lph                  DOUBLE PRECISION NOT NULL DEFAULT 985.0,
    cartridge_delta_p_bar               DOUBLE PRECISION NOT NULL DEFAULT 0.85,
    multimedia_delta_p_bar              DOUBLE PRECISION NOT NULL DEFAULT 0.25,
    membrane_rejection_pct              DOUBLE PRECISION NOT NULL DEFAULT 98.0,
    normalized_flow_decline_pct         DOUBLE PRECISION NOT NULL DEFAULT 4.0,
    carbon_remaining_days               INTEGER NOT NULL DEFAULT 21,
    chlorine_mg_l                       DOUBLE PRECISION NULL,
    resin_remaining_days                INTEGER NOT NULL DEFAULT 150,
    hardness_mg_l                       DOUBLE PRECISION NOT NULL DEFAULT 2.0,
    antiscalant_liters                  DOUBLE PRECISION NOT NULL DEFAULT 12.0,
    antiscalant_tank_capacity_liters    DOUBLE PRECISION NOT NULL DEFAULT 50.0,
    antiscalant_daily_usage_liters      DOUBLE PRECISION NOT NULL DEFAULT 2.0,
    regeneration_salt_kg                DOUBLE PRECISION NOT NULL DEFAULT 15.0,
    regeneration_salt_capacity_kg       DOUBLE PRECISION NOT NULL DEFAULT 125.0,
    regeneration_salt_daily_usage_kg    DOUBLE PRECISION NOT NULL DEFAULT 5.0,
    uv_lamp_hours_used                  DOUBLE PRECISION NOT NULL DEFAULT 3240.0,
    uv_lamp_rated_hours                 DOUBLE PRECISION NOT NULL DEFAULT 9000.0,
    is_simulated_baseline               BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at                          TIMESTAMPTZ NOT NULL,
    updated_by                          TEXT NOT NULL DEFAULT 'system'
);

CREATE TABLE IF NOT EXISTS ro_shift_readings (
    reading_id                  TEXT PRIMARY KEY,
    idempotency_key             TEXT UNIQUE NULL,
    asset_id                    TEXT NOT NULL,
    date_iso                    TEXT NOT NULL,
    shift_code                  TEXT NOT NULL CHECK (shift_code IN ('AM', 'PM')),
    filter_inlet_bar            DOUBLE PRECISION NOT NULL,
    filter_outlet_bar           DOUBLE PRECISION NOT NULL,
    ro_inlet_bar                DOUBLE PRECISION NOT NULL,
    ro_reject_bar               DOUBLE PRECISION NOT NULL,
    product_lph                 DOUBLE PRECISION NOT NULL,
    reject_lph                  DOUBLE PRECISION NOT NULL,
    feed_conductivity_us_cm     DOUBLE PRECISION NOT NULL,
    product_conductivity_us_cm  DOUBLE PRECISION NOT NULL,
    temp_c                      DOUBLE PRECISION NOT NULL,
    chemical_pct                DOUBLE PRECISION NOT NULL,
    hardness_mg_l               DOUBLE PRECISION NOT NULL,
    chlorine_mg_l               DOUBLE PRECISION NULL,
    leaks_detected              BOOLEAN NOT NULL DEFAULT FALSE,
    operator_name               TEXT NOT NULL DEFAULT 'Operator',
    filter_delta_p_bar          DOUBLE PRECISION NOT NULL,
    ro_delta_p_bar              DOUBLE PRECISION NOT NULL,
    recovery_pct                DOUBLE PRECISION NOT NULL,
    rejection_pct               DOUBLE PRECISION NOT NULL,
    normalized_flow_decline_pct DOUBLE PRECISION NOT NULL,
    validation_warnings_json    TEXT NOT NULL DEFAULT '[]',
    recorded_at                 TIMESTAMPTZ NOT NULL,
    synced_at                   TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_ro_shift_readings_asset_date
    ON ro_shift_readings (asset_id, date_iso DESC, recorded_at DESC);

CREATE TABLE IF NOT EXISTS ro_pm_tasks (
    task_key                    TEXT PRIMARY KEY,
    asset_id                    TEXT NOT NULL,
    code                        TEXT NOT NULL,
    activity                    TEXT NOT NULL,
    frequency                   TEXT NOT NULL,
    interval_days               INTEGER NULL,
    responsible                 TEXT NOT NULL,
    last_completed_date_iso     TEXT NULL,
    next_due_date_iso           TEXT NULL,
    observation                 TEXT NOT NULL DEFAULT '',
    action_basis                TEXT NOT NULL DEFAULT '',
    condition_review_required   BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at                  TIMESTAMPTZ NOT NULL,
    updated_by                  TEXT NOT NULL DEFAULT 'system'
);

CREATE INDEX IF NOT EXISTS idx_ro_pm_tasks_asset_code
    ON ro_pm_tasks (asset_id, code ASC);

CREATE TABLE IF NOT EXISTS ro_major_service_history (
    service_id                  TEXT PRIMARY KEY,
    idempotency_key             TEXT UNIQUE NULL,
    asset_id                    TEXT NOT NULL,
    date_iso                    TEXT NOT NULL,
    service_type                TEXT NOT NULL,
    status                      TEXT NOT NULL,
    trigger_reason              TEXT NOT NULL,
    before_metric               TEXT NOT NULL DEFAULT '',
    after_metric                TEXT NOT NULL DEFAULT '',
    parts_materials             TEXT NOT NULL DEFAULT '',
    technician_name             TEXT NOT NULL DEFAULT 'Technician',
    verification_notes          TEXT NOT NULL DEFAULT '',
    created_at                  TIMESTAMPTZ NOT NULL,
    updated_at                  TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_ro_major_service_asset_date
    ON ro_major_service_history (asset_id, date_iso DESC);
