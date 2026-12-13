-- Migration 011: Locked Pre-Departure Work Done, Dashboard-Priced New Work Orders & Photo-Gated Completion

CREATE TABLE IF NOT EXISTS job_work_done_items (
    work_item_id                 TEXT PRIMARY KEY,
    idempotency_key              TEXT NOT NULL UNIQUE,
    job_card_id                  TEXT NOT NULL REFERENCES job_cards(id) ON DELETE CASCADE,
    asset_id                     TEXT NULL,
    channel_id                   TEXT NOT NULL,
    origin_type                  TEXT NOT NULL CHECK (origin_type IN ('PRE_DEPARTURE_BASELINE', 'ADDITIONAL_WORK_ORDER')),
    lock_state                   TEXT NOT NULL DEFAULT 'DRAFT' CHECK (lock_state IN ('DRAFT', 'LOCKED_READ_ONLY')),
    approval_status              TEXT NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (approval_status IN ('NOT_REQUIRED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED')),
    title                        TEXT NOT NULL,
    description                  TEXT NOT NULL DEFAULT '',
    category                     TEXT NOT NULL DEFAULT 'Service',
    service_item_code            TEXT NOT NULL DEFAULT 'SVC-WORK',
    qty                          REAL NOT NULL DEFAULT 1.0,
    unit_rate                    REAL NULL,
    is_billable                  INTEGER NOT NULL DEFAULT 1,
    coverage_type                TEXT NOT NULL DEFAULT 'Billable' CHECK (coverage_type IN ('Billable', 'Warranty', 'AMC', 'Goodwill')),
    line_total                   REAL NOT NULL DEFAULT 0.0,
    request_evidence_photo_id    TEXT NULL,
    requested_by_tech_id         TEXT NULL,
    requested_at_device          TEXT NULL,
    approved_by_admin_id         TEXT NULL,
    approved_at_server           TEXT NULL,
    rejection_reason             TEXT NULL,
    completion_status            TEXT NOT NULL DEFAULT 'PENDING' CHECK (completion_status IN ('PENDING', 'COMPLETED')),
    completion_photo_id          TEXT NULL,
    completion_photo_local_uri   TEXT NULL,
    completion_photo_remote_url  TEXT NULL,
    completed_by_tech_id         TEXT NULL,
    completed_at_device          TEXT NULL,
    completed_monotonic_ms       INTEGER NOT NULL DEFAULT 0,
    completed_at_server          TEXT NULL,
    created_at                   TEXT NOT NULL,
    updated_at                   TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_work_done_job_card
    ON job_work_done_items (job_card_id, origin_type, created_at ASC);

CREATE INDEX IF NOT EXISTS idx_work_done_approval_completion
    ON job_work_done_items (job_card_id, approval_status, completion_status);
