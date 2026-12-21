-- Migration 012: Asset Service Requests & Assistance Tickets for Operators & Clients

CREATE TABLE IF NOT EXISTS asset_service_requests (
    request_id           TEXT PRIMARY KEY,
    idempotency_key      TEXT NOT NULL UNIQUE,
    asset_id             TEXT NOT NULL,
    site_name            TEXT NULL,
    requested_by_contact TEXT NOT NULL,
    requested_by_role    TEXT NOT NULL CHECK (requested_by_role IN ('Operator', 'Client_Signer', 'Technician', 'Admin')),
    category             TEXT NOT NULL CHECK (category IN ('BREAKDOWN', 'CONSUMABLE_REFILL', 'TECHNICAL_ASSISTANCE', 'OTHER')),
    urgency              TEXT NOT NULL CHECK (urgency IN ('Low', 'Normal', 'High', 'Critical')),
    description          TEXT NOT NULL,
    photo_attachment_ids TEXT NULL, -- JSON array of attachment/photo IDs
    status               TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'DISPATCHED_TO_JOB_CARD', 'RESOLVED', 'CANCELLED')),
    job_card_id          TEXT NULL, -- Populated when converted to a job card
    resolution_notes     TEXT NULL,
    created_at           TEXT NOT NULL,
    updated_at           TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_service_requests_asset
    ON asset_service_requests (asset_id, status, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_asset_service_requests_status
    ON asset_service_requests (status, urgency, created_at DESC);
