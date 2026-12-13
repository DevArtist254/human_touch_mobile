-- Migration 009: Departure/Arrival Timer, Transport Receipts List & Site Geolocation Start-Work Gate

CREATE TABLE IF NOT EXISTS travel_sessions (
    travel_id               TEXT PRIMARY KEY,
    idempotency_key         TEXT NOT NULL UNIQUE,
    job_card_id             TEXT NOT NULL UNIQUE,
    asset_id                TEXT NULL,
    channel_id              TEXT NOT NULL,
    technician_id           TEXT NOT NULL,
    technician_name         TEXT NOT NULL DEFAULT '',
    departed_at_device      TEXT NULL,
    departed_monotonic_ms   INTEGER NULL,
    departed_lat            REAL NULL,
    departed_lng            REAL NULL,
    departed_server_at      TEXT NULL,
    arrived_at_device       TEXT NULL,
    arrived_monotonic_ms    INTEGER NULL,
    arrived_lat             REAL NULL,
    arrived_lng             REAL NULL,
    arrived_accuracy_m      REAL NULL,
    arrived_server_at       TEXT NULL,
    travel_duration_ms      INTEGER NOT NULL DEFAULT 0,
    site_lat                REAL NULL,
    site_lng                REAL NULL,
    geofence_radius_m       REAL NOT NULL DEFAULT 200.0,
    distance_to_site_m      REAL NULL,
    is_mock_location        INTEGER NOT NULL DEFAULT 0,
    geo_sync_status         TEXT NOT NULL DEFAULT 'PENDING_SYNC'
        CHECK (geo_sync_status IN ('PENDING_SYNC', 'MATCHED', 'OUT_OF_RANGE', 'MOCK_FLAGGED', 'ADMIN_OVERRIDE')),
    geo_override_reason     TEXT NULL,
    geo_override_by         TEXT NULL,
    work_start_unlocked     INTEGER NOT NULL DEFAULT 0,
    total_receipts_amount   REAL NOT NULL DEFAULT 0.0,
    transport_min_amount    REAL NULL,
    transport_max_amount    REAL NULL,
    transport_range_status  TEXT NOT NULL DEFAULT 'WITHIN_RANGE'
        CHECK (transport_range_status IN ('WITHIN_RANGE', 'BELOW_MIN', 'ABOVE_MAX_FLAGGED')),
    created_at              TEXT NOT NULL,
    updated_at              TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_travel_sessions_job_card
    ON travel_sessions (job_card_id);
CREATE INDEX IF NOT EXISTS idx_travel_sessions_asset
    ON travel_sessions (asset_id);
CREATE INDEX IF NOT EXISTS idx_travel_sessions_technician
    ON travel_sessions (technician_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS transport_receipt_items (
    receipt_id              TEXT PRIMARY KEY,
    idempotency_key         TEXT NOT NULL UNIQUE,
    travel_id               TEXT NOT NULL,
    job_card_id             TEXT NOT NULL,
    amount                  REAL NOT NULL CHECK (amount > 0),
    currency                TEXT NOT NULL DEFAULT 'KES',
    category_label          TEXT NOT NULL DEFAULT 'Other'
        CHECK (category_label IN ('Fuel', 'Fare', 'Toll', 'Parking', 'Other')),
    note                    TEXT NOT NULL DEFAULT '',
    local_photo_uri         TEXT NULL,
    compressed_photo_uri    TEXT NULL,
    remote_photo_url        TEXT NULL,
    thumbnail_url           TEXT NULL,
    storage_rel_path        TEXT NULL,
    captured_at_device      TEXT NOT NULL,
    server_received_at      TEXT NOT NULL,
    upload_status           TEXT NOT NULL DEFAULT 'Synced'
        CHECK (upload_status IN ('Queued', 'Uploading', 'Synced', 'Failed')),
    created_at              TEXT NOT NULL,
    FOREIGN KEY (travel_id) REFERENCES travel_sessions(travel_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_transport_receipts_travel
    ON transport_receipt_items (travel_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_transport_receipts_job_card
    ON transport_receipt_items (job_card_id, created_at ASC);
