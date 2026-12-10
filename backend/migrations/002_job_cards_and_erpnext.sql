-- Purveyor Job Card Module & ERPNext Stock Entry / Draft Sales Invoice Handoff Schema
-- Target: PostgreSQL 15+ (mirrored in SQLite repository adapter)

CREATE TABLE IF NOT EXISTS asset_filter_units (
    unit_id                 VARCHAR(128) PRIMARY KEY,
    asset_id                VARCHAR(128) NOT NULL,
    unit_name               VARCHAR(255) NOT NULL,
    media_type              VARCHAR(128) NOT NULL DEFAULT 'Filter Cartridge',
    service_interval_days   INTEGER NOT NULL DEFAULT 90,
    cycles_since_reset      INTEGER NOT NULL DEFAULT 0,
    last_reset_at           TIMESTAMPTZ NULL,
    last_reset_job_card_id  VARCHAR(128) NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_filter_units_asset
    ON asset_filter_units (asset_id);

CREATE TABLE IF NOT EXISTS job_cards (
    id                      VARCHAR(128) PRIMARY KEY,
    job_card_no             VARCHAR(128) NOT NULL UNIQUE,
    asset_id                VARCHAR(128) NOT NULL,
    client_name             VARCHAR(255) NOT NULL,
    erpnext_customer_id     VARCHAR(128) NOT NULL,
    site_name               VARCHAR(255) NOT NULL DEFAULT '',
    site_location           VARCHAR(255) NOT NULL,
    system_type             VARCHAR(128) NOT NULL DEFAULT 'RO Plant',
    job_type                VARCHAR(64) NOT NULL CHECK (job_type IN (
        'Quarterly Preventive Service',
        'Complains/Faults',
        'Installation/Commissioning',
        'Other'
    )),
    urgency                 VARCHAR(32) NOT NULL DEFAULT 'Normal' CHECK (urgency IN ('Low', 'Normal', 'High', 'Critical')),
    status                  VARCHAR(32) NOT NULL CHECK (status IN (
        'Assigned',
        'Accepted',
        'En_Route',
        'Arrived',
        'Pre_Checklist',
        'In_Progress',
        'Post_Checklist',
        'Sign_Off',
        'Completed',
        'Pending_Client_Sign_Off'
    )),
    assigned_technician     VARCHAR(128) NOT NULL,
    device_id               VARCHAR(128) NULL,
    travel_milestones_json  JSONB NOT NULL DEFAULT '[]'::jsonb,
    pre_checklist_json      JSONB NOT NULL DEFAULT '[]'::jsonb,
    post_checklist_json     JSONB NOT NULL DEFAULT '[]'::jsonb,
    timer_sessions_json     JSONB NOT NULL DEFAULT '[]'::jsonb,
    before_telemetry_json   JSONB NOT NULL DEFAULT '{}'::jsonb,
    after_telemetry_json    JSONB NOT NULL DEFAULT '{}'::jsonb,
    work_done_items_json    JSONB NOT NULL DEFAULT '[]'::jsonb,
    parts_used_json         JSONB NOT NULL DEFAULT '[]'::jsonb,
    cost_breakdown_json     JSONB NOT NULL DEFAULT '{}'::jsonb,
    technician_signoff_json JSONB NULL,
    client_signoff_json     JSONB NULL,
    idempotency_key         VARCHAR(255) NOT NULL UNIQUE,
    device_timestamp        TIMESTAMPTZ NULL,
    monotonic_elapsed_ms    BIGINT NULL,
    server_received_at      TIMESTAMPTZ NOT NULL,
    clock_skew_seconds      DOUBLE PRECISION NULL,
    clock_skew_flagged      BOOLEAN NOT NULL DEFAULT FALSE,
    verification_status     VARCHAR(32) NOT NULL DEFAULT 'Verified',
    erpnext_stock_entry_id  VARCHAR(128) NULL,
    erpnext_sales_invoice_id VARCHAR(128) NULL,
    updated_at              TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_job_cards_tech_status
    ON job_cards (assigned_technician, status);

CREATE INDEX IF NOT EXISTS idx_job_cards_asset
    ON job_cards (asset_id, server_received_at DESC);

CREATE TABLE IF NOT EXISTS erpnext_stock_entries (
    stock_entry_id          VARCHAR(128) PRIMARY KEY,
    job_card_id             VARCHAR(128) NOT NULL UNIQUE REFERENCES job_cards(id),
    stock_entry_type        VARCHAR(64) NOT NULL DEFAULT 'Material Issue',
    warehouse               VARCHAR(128) NOT NULL DEFAULT 'Main Depot - PURV',
    payload_json            JSONB NOT NULL,
    synced_to_erpnext       BOOLEAN NOT NULL DEFAULT FALSE,
    server_created_at       TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS erpnext_sales_invoices (
    sales_invoice_id        VARCHAR(128) PRIMARY KEY,
    job_card_id             VARCHAR(128) NOT NULL UNIQUE REFERENCES job_cards(id),
    customer_id             VARCHAR(128) NOT NULL,
    docstatus               INTEGER NOT NULL DEFAULT 0, -- 0 = Draft
    grand_total             DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    payload_json            JSONB NOT NULL,
    synced_to_erpnext       BOOLEAN NOT NULL DEFAULT FALSE,
    server_created_at       TIMESTAMPTZ NOT NULL
);
