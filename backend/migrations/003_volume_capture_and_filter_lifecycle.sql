-- Purveyor Camera-Captured Volume (m³) & Filter Lifecycle / RUL Schema
-- Compatible with PostgreSQL 14+ and mirrored in PurveyorDatabase (SQLite).

ALTER TABLE asset_filter_units ADD COLUMN cumulative_volume_m3 DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN volume_since_backwash_m3 DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN rated_capacity_m3 DOUBLE PRECISION NOT NULL DEFAULT 1000.0;
ALTER TABLE asset_filter_units ADD COLUMN backwash_volume_threshold_m3 DOUBLE PRECISION NOT NULL DEFAULT 120.0;
ALTER TABLE asset_filter_units ADD COLUMN bed_volume_m3 DOUBLE PRECISION NOT NULL DEFAULT 0.25;
ALTER TABLE asset_filter_units ADD COLUMN nominal_flow_rate_m3h DOUBLE PRECISION NOT NULL DEFAULT 2.0;
ALTER TABLE asset_filter_units ADD COLUMN max_turbidity_ntu DOUBLE PRECISION NOT NULL DEFAULT 1.0;
ALTER TABLE asset_filter_units ADD COLUMN latest_flow_rate_m3h DOUBLE PRECISION NULL;
ALTER TABLE asset_filter_units ADD COLUMN daily_throughput_m3_day DOUBLE PRECISION NULL;
ALTER TABLE asset_filter_units ADD COLUMN flow_loss_pct DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN bed_volumes_treated DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN solids_loading_kg DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN adsorption_loading_kg DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN iron_loading_kg DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN contaminant_removed_kg DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN latest_turbidity_ntu DOUBLE PRECISION NULL;
ALTER TABLE asset_filter_units ADD COLUMN rul_remaining_m3 DOUBLE PRECISION NOT NULL DEFAULT 1000.0;
ALTER TABLE asset_filter_units ADD COLUMN rul_estimated_days DOUBLE PRECISION NULL;
ALTER TABLE asset_filter_units ADD COLUMN backwash_required BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE asset_filter_units ADD COLUMN predictive_risk_score DOUBLE PRECISION NOT NULL DEFAULT 0.0;
ALTER TABLE asset_filter_units ADD COLUMN lifecycle_status VARCHAR(32) NOT NULL DEFAULT 'Healthy';
ALTER TABLE asset_filter_units ADD COLUMN last_volume_reading_id VARCHAR(64) NULL;
ALTER TABLE asset_filter_units ADD COLUMN last_volume_captured_at TIMESTAMPTZ NULL;

CREATE TABLE IF NOT EXISTS volume_capture_readings (
    reading_id                VARCHAR(64) PRIMARY KEY,
    idempotency_key           VARCHAR(128) NOT NULL UNIQUE,
    asset_id                  VARCHAR(128) NOT NULL,
    filter_unit_id            VARCHAR(64) NULL REFERENCES asset_filter_units(unit_id),
    meter_type                VARCHAR(40) NOT NULL CHECK (
        meter_type IN ('Mechanical_Register_m3', 'Digital_Totalizer_m3', 'Flow_Gauge')
    ),
    meter_serial_or_label     VARCHAR(128) NOT NULL DEFAULT '',
    photo_uri                 TEXT NOT NULL,
    photo_remote_url          TEXT NULL,
    photo_sha256              VARCHAR(128) NULL,
    ocr_suggested_volume_m3   DOUBLE PRECISION NULL,
    ocr_confidence            DOUBLE PRECISION NULL,
    confirmed_volume_m3       DOUBLE PRECISION NOT NULL,
    captured_at_device        TIMESTAMPTZ NOT NULL,
    monotonic_elapsed_ms      BIGINT NOT NULL,
    server_received_at        TIMESTAMPTZ NOT NULL,
    clock_skew_seconds        DOUBLE PRECISION NULL,
    clock_skew_flagged        BOOLEAN NOT NULL DEFAULT FALSE,
    previous_reading_id       VARCHAR(64) NULL REFERENCES volume_capture_readings(reading_id),
    previous_volume_m3        DOUBLE PRECISION NULL,
    delta_volume_m3           DOUBLE PRECISION NULL,
    elapsed_hours_since_prev  DOUBLE PRECISION NULL,
    derived_flow_rate_m3h     DOUBLE PRECISION NULL,
    is_meter_rollover_or_reset BOOLEAN NOT NULL DEFAULT FALSE,
    verification_flag         VARCHAR(32) NOT NULL CHECK (verification_flag IN ('Verified', 'Needs_Review')),
    anomaly_flags_json        JSONB NOT NULL DEFAULT '[]'::jsonb,
    turbidity_ntu             DOUBLE PRECISION NULL,
    influent_tss_mg_l         DOUBLE PRECISION NULL,
    influent_toc_mg_l         DOUBLE PRECISION NULL,
    influent_iron_mg_l        DOUBLE PRECISION NULL,
    influent_tds_ppm          DOUBLE PRECISION NULL,
    effluent_tds_ppm          DOUBLE PRECISION NULL,
    recorded_by_subject_id    VARCHAR(128) NOT NULL,
    recorded_by_role          VARCHAR(32) NOT NULL,
    device_id                 VARCHAR(128) NULL
);

CREATE INDEX IF NOT EXISTS idx_vol_readings_asset_unit_time
    ON volume_capture_readings(asset_id, filter_unit_id, captured_at_device DESC);

CREATE TABLE IF NOT EXISTS asset_channel_alerts (
    alert_id                  VARCHAR(64) PRIMARY KEY,
    asset_id                  VARCHAR(128) NOT NULL,
    filter_unit_id            VARCHAR(64) NULL REFERENCES asset_filter_units(unit_id),
    reading_id                VARCHAR(64) NULL REFERENCES volume_capture_readings(reading_id),
    alert_type                VARCHAR(48) NOT NULL,
    severity                  VARCHAR(16) NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    title                     VARCHAR(255) NOT NULL,
    message                   TEXT NOT NULL,
    metrics_json              JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at                TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_alerts_asset_time
    ON asset_channel_alerts(asset_id, created_at DESC);
