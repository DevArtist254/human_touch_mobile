-- Migration 013: Unified Work Order & Part Request with Automatic Transport Billing

CREATE TABLE IF NOT EXISTS unified_additional_requests (
    request_id           TEXT PRIMARY KEY,
    idempotency_key      TEXT NOT NULL UNIQUE,
    job_card_id          TEXT NOT NULL REFERENCES job_cards(id) ON DELETE CASCADE,
    asset_id             TEXT NULL,
    requested_by_tech_id TEXT NOT NULL,
    reason               TEXT NOT NULL,
    work_items_json      TEXT NOT NULL DEFAULT '[]',
    part_items_json      TEXT NOT NULL DEFAULT '[]',
    transport_rate       REAL NULL, -- Transport fee submitted by tech
    evidence_photo_id    TEXT NULL,
    approval_status      TEXT NOT NULL DEFAULT 'PENDING_APPROVAL' CHECK (approval_status IN ('PENDING_APPROVAL', 'APPROVED', 'REJECTED')),
    approved_by_admin_id TEXT NULL,
    approved_at          TEXT NULL,
    rejection_reason     TEXT NULL,
    created_at           TEXT NOT NULL,
    updated_at           TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_unified_requests_job_card
    ON unified_additional_requests (job_card_id, approval_status, created_at DESC);
