"""Relational persistence repository for Purveyor Auth, Geo, Time & Audit.

Uses SQLite locally (defaulting to in-memory for tests or a configured file path)
while mirroring the exact PostgreSQL schema in `backend/migrations/001_initial_auth_geo_time.sql`.
"""

from __future__ import annotations

from datetime import datetime, timezone
import hmac
import json
import sqlite3
import threading
from typing import Any, Optional

from .security import normalize_contact_identifier


def to_iso(dt: Optional[datetime]) -> Optional[str]:
    if dt is None:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc).isoformat()


def from_iso(value: Optional[str]) -> Optional[datetime]:
    if not value:
        return None
    parsed = datetime.fromisoformat(value)
    if parsed.tzinfo is None:
        return parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


SQLITE_SCHEMA = """
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS technician_accounts (
    technician_id       TEXT PRIMARY KEY,
    username            TEXT NOT NULL UNIQUE,
    full_name           TEXT NOT NULL,
    password_hash       TEXT NOT NULL,
    role                TEXT NOT NULL DEFAULT 'Technician',
    profile_photo_url   TEXT NULL,
    is_active           INTEGER NOT NULL DEFAULT 1,
    created_at          TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS registered_devices (
    device_id           TEXT PRIMARY KEY,
    device_label        TEXT NOT NULL,
    assigned_technician TEXT NOT NULL REFERENCES technician_accounts(technician_id),
    platform            TEXT NOT NULL DEFAULT 'Android',
    app_version         TEXT NOT NULL DEFAULT '1.0.0',
    status              TEXT NOT NULL CHECK (status IN ('Pending_Approval', 'Active', 'Revoked', 'Lost_Stolen')),
    registered_at       TEXT NOT NULL,
    revoked_at          TEXT NULL,
    revoked_reason      TEXT NULL,
    last_seen_at        TEXT NULL,
    last_lat            REAL NULL,
    last_lng            REAL NULL
);

CREATE TABLE IF NOT EXISTS asset_qr_access (
    qr_token_id         TEXT PRIMARY KEY,
    asset_id            TEXT NOT NULL,
    site_name           TEXT NOT NULL DEFAULT '',
    site_lat            REAL NOT NULL,
    site_lng            REAL NOT NULL,
    geofence_radius_m   REAL NOT NULL DEFAULT 200.0,
    allowed_contacts    TEXT NOT NULL DEFAULT '[]',
    is_active           INTEGER NOT NULL DEFAULT 1,
    expires_at          TEXT NULL,
    created_at          TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS qr_otp_challenges (
    challenge_id        TEXT PRIMARY KEY,
    qr_token_id         TEXT NOT NULL REFERENCES asset_qr_access(qr_token_id),
    asset_id            TEXT NOT NULL,
    contact             TEXT NOT NULL,
    contact_name        TEXT NOT NULL,
    role                TEXT NOT NULL CHECK (role IN ('Operator', 'Client_Signer')),
    channel             TEXT NOT NULL CHECK (channel IN ('sms', 'email', 'magic_link', 'sandbox_app')),
    otp_hash            TEXT NOT NULL,
    sandbox_id          TEXT NULL,
    is_consumed         INTEGER NOT NULL DEFAULT 0,
    attempts            INTEGER NOT NULL DEFAULT 0,
    expires_at          TEXT NOT NULL,
    server_created_at   TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS auth_sessions (
    session_id          TEXT PRIMARY KEY,
    subject_type        TEXT NOT NULL CHECK (subject_type IN ('Technician', 'Operator', 'Client_Signer', 'Inventory_Manager')),
    subject_id          TEXT NOT NULL,
    role                TEXT NOT NULL CHECK (role IN ('Technician', 'Operator', 'Client_Signer', 'Inventory_Manager')),
    device_id           TEXT NULL REFERENCES registered_devices(device_id),
    scoped_asset_id     TEXT NULL,
    qr_token_id         TEXT NULL,
    bound_lat           REAL NULL,
    bound_lng           REAL NULL,
    geofence_radius_m   REAL NULL,
    last_verified_lat   REAL NULL,
    last_verified_lng   REAL NULL,
    is_revoked          INTEGER NOT NULL DEFAULT 0,
    revoked_reason      TEXT NULL,
    expires_at          TEXT NOT NULL,
    absolute_expires_at TEXT NULL,
    last_refreshed_at   TEXT NULL,
    server_created_at   TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS refresh_token_records (
    token_id            TEXT PRIMARY KEY,
    token_family_id     TEXT NOT NULL,
    session_id          TEXT NOT NULL REFERENCES auth_sessions(session_id),
    refresh_token_hash  TEXT NOT NULL UNIQUE,
    parent_token_id     TEXT NULL REFERENCES refresh_token_records(token_id),
    is_used             INTEGER NOT NULL DEFAULT 0,
    is_revoked          INTEGER NOT NULL DEFAULT 0,
    used_at             TEXT NULL,
    expires_at          TEXT NOT NULL,
    last_verified_lat   REAL NULL,
    last_verified_lng   REAL NULL,
    server_created_at   TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS time_and_geo_audit_logs (
    event_id            TEXT PRIMARY KEY,
    idempotency_key     TEXT NOT NULL UNIQUE,
    session_id          TEXT NULL,
    subject_id          TEXT NOT NULL,
    role                TEXT NOT NULL,
    device_id           TEXT NULL,
    asset_id            TEXT NULL,
    action_type         TEXT NOT NULL CHECK (action_type IN (
        'LOGIN',
        'TOKEN_REFRESH',
        'GEO_MISMATCH',
        'CLOCK_SKEW_FLAGGED',
        'TRAVEL_MILESTONE',
        'TIMER_EVENT',
        'METER_LOG',
        'JOB_CARD_SUBMIT',
        'CLIENT_SIGN_OFF',
        'DEVICE_REVOKED'
    )),
    device_timestamp    TEXT NULL,
    monotonic_offset_ms INTEGER NULL,
    server_received_at  TEXT NOT NULL,
    clock_skew_seconds  REAL NULL,
    lat                 REAL NULL,
    lng                 REAL NULL,
    accuracy_m          REAL NULL,
    distance_from_site_m REAL NULL,
    within_geofence     INTEGER NULL,
    is_mock_location    INTEGER NOT NULL DEFAULT 0,
    verification_status TEXT NOT NULL CHECK (verification_status IN ('Verified', 'Flagged_Review', 'Rejected')),
    metadata_json       TEXT NOT NULL DEFAULT '{}'
);

CREATE TABLE IF NOT EXISTS operational_events (
    event_id            TEXT PRIMARY KEY,
    idempotency_key     TEXT NOT NULL UNIQUE,
    session_id          TEXT NOT NULL REFERENCES auth_sessions(session_id),
    subject_id          TEXT NOT NULL,
    role                TEXT NOT NULL,
    device_id           TEXT NULL,
    asset_id            TEXT NULL,
    action_type         TEXT NOT NULL,
    device_timestamp    TEXT NULL,
    monotonic_offset_ms INTEGER NULL,
    reconstructed_duration_ms INTEGER NULL,
    server_received_at  TEXT NOT NULL,
    clock_skew_seconds  REAL NULL,
    clock_skew_flagged  INTEGER NOT NULL DEFAULT 0,
    verification_status TEXT NOT NULL,
    payload_json        TEXT NOT NULL DEFAULT '{}'
);

CREATE TABLE IF NOT EXISTS asset_filter_units (
    unit_id                      TEXT PRIMARY KEY,
    asset_id                     TEXT NOT NULL,
    unit_name                    TEXT NOT NULL,
    media_type                   TEXT NOT NULL DEFAULT 'Filter Cartridge',
    service_interval_days        INTEGER NOT NULL DEFAULT 90,
    cycles_since_reset           INTEGER NOT NULL DEFAULT 0,
    last_reset_at                TEXT NULL,
    last_reset_job_card_id       TEXT NULL,
    cumulative_volume_m3         REAL NOT NULL DEFAULT 0.0,
    volume_since_backwash_m3     REAL NOT NULL DEFAULT 0.0,
    rated_capacity_m3            REAL NOT NULL DEFAULT 1000.0,
    backwash_volume_threshold_m3 REAL NOT NULL DEFAULT 120.0,
    bed_volume_m3                REAL NOT NULL DEFAULT 0.25,
    nominal_flow_rate_m3h        REAL NOT NULL DEFAULT 2.0,
    max_turbidity_ntu            REAL NOT NULL DEFAULT 1.0,
    latest_flow_rate_m3h         REAL NULL,
    daily_throughput_m3_day      REAL NULL,
    flow_loss_pct                REAL NOT NULL DEFAULT 0.0,
    bed_volumes_treated          REAL NOT NULL DEFAULT 0.0,
    solids_loading_kg            REAL NOT NULL DEFAULT 0.0,
    adsorption_loading_kg        REAL NOT NULL DEFAULT 0.0,
    iron_loading_kg              REAL NOT NULL DEFAULT 0.0,
    contaminant_removed_kg       REAL NOT NULL DEFAULT 0.0,
    latest_turbidity_ntu         REAL NULL,
    rul_remaining_m3             REAL NOT NULL DEFAULT 1000.0,
    rul_estimated_days           REAL NULL,
    backwash_required            INTEGER NOT NULL DEFAULT 0,
    predictive_risk_score        REAL NOT NULL DEFAULT 0.0,
    lifecycle_status             TEXT NOT NULL DEFAULT 'Healthy',
    last_volume_reading_id       TEXT NULL,
    last_volume_captured_at      TEXT NULL,
    technology_type              TEXT NOT NULL DEFAULT 'Sand_Multimedia',
    head_type                    TEXT NOT NULL DEFAULT 'MANUAL',
    auto_head_recommended_schedule TEXT NULL,
    auto_head_configured_schedule  TEXT NULL,
    auto_head_last_checked_at    TEXT NULL,
    auto_head_check_interval_days INTEGER NOT NULL DEFAULT 14,
    backwash_cycle_count         INTEGER NOT NULL DEFAULT 0,
    last_backwash_at             TEXT NULL,
    latest_pri_score             REAL NULL,
    recovery_status              TEXT NOT NULL DEFAULT 'HEALTHY',
    consecutive_low_recovery_cycles INTEGER NOT NULL DEFAULT 0,
    latest_delta_p_bar           REAL NULL,
    max_delta_p_bar              REAL NOT NULL DEFAULT 1.5,
    replacement_part_item_code   TEXT NOT NULL DEFAULT 'PART-FILTER-MEDIA',
    rated_contaminant_load       REAL NULL,
    auto_schedule_mode           TEXT NULL,
    auto_interval_days           INTEGER NULL,
    auto_cycles_per_interval     INTEGER NULL,
    operator_check_cadence       TEXT NULL
);

CREATE TABLE IF NOT EXISTS filter_maintenance_cycles (
    cycle_id                    TEXT PRIMARY KEY,
    unit_id                     TEXT NOT NULL REFERENCES asset_filter_units(unit_id),
    asset_id                    TEXT NOT NULL,
    cycle_type                  TEXT NOT NULL CHECK (
        cycle_type IN ('BACKWASH', 'REGENERATION', 'CIP', 'AUTO_HEAD_CHECK')
    ),
    head_type                   TEXT NOT NULL CHECK (head_type IN ('AUTOMATIC', 'MANUAL')),
    pre_flow_m3h                REAL NULL,
    post_flow_m3h               REAL NULL,
    pre_delta_p_bar             REAL NULL,
    post_delta_p_bar            REAL NULL,
    pre_turbidity_ntu           REAL NULL,
    post_turbidity_ntu          REAL NULL,
    pri_score                   REAL NULL,
    recovery_status             TEXT NOT NULL DEFAULT 'HEALTHY',
    observed_auto_schedule      TEXT NULL,
    notes                       TEXT NOT NULL DEFAULT '',
    performed_by                TEXT NOT NULL,
    performed_at                TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS admin_action_prompts (
    prompt_id                   TEXT PRIMARY KEY,
    dedup_key                   TEXT NOT NULL,
    asset_id                    TEXT NOT NULL,
    filter_unit_id              TEXT NOT NULL REFERENCES asset_filter_units(unit_id),
    unit_name                   TEXT NOT NULL,
    technology_type             TEXT NOT NULL,
    head_type                   TEXT NOT NULL CHECK (head_type IN ('AUTOMATIC', 'MANUAL')),
    prompt_reason               TEXT NOT NULL CHECK (
        prompt_reason IN (
            'FILTER_CHANGE_DUE',
            'FILTER_CHANGE_WARNING',
            'AUTO_HEAD_SETTING_MISMATCH',
            'AUTO_HEAD_CHECK_OVERDUE',
            'METER_OR_FLOW_ANOMALY'
        )
    ),
    decision_action             TEXT NOT NULL,
    severity                    TEXT NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    status                      TEXT NOT NULL DEFAULT 'OPEN' CHECK (
        status IN ('OPEN', 'ACKNOWLEDGED', 'JOB_CARD_CREATED', 'RESOLVED')
    ),
    title                       TEXT NOT NULL,
    summary                     TEXT NOT NULL,
    recommended_next_step       TEXT NOT NULL,
    quick_action_type           TEXT NOT NULL,
    quick_action_payload_json   TEXT NOT NULL DEFAULT '{}',
    evidence_snapshot_json      TEXT NOT NULL DEFAULT '{}',
    fingerprint_rul_m3          REAL NULL,
    fingerprint_rul_days        REAL NULL,
    fingerprint_status          TEXT NOT NULL DEFAULT '',
    fingerprint_reading_id      TEXT NULL,
    linked_job_card_id          TEXT NULL,
    follow_up_outcome           TEXT NOT NULL DEFAULT 'PENDING_CALL',
    client_feedback             TEXT NOT NULL DEFAULT '',
    next_reminder_at            TEXT NULL,
    contact_name                TEXT NOT NULL DEFAULT '',
    contact_phone               TEXT NOT NULL DEFAULT '',
    feedback_history_json       TEXT NOT NULL DEFAULT '[]',
    occurrence_count            INTEGER NOT NULL DEFAULT 1,
    created_at                  TEXT NOT NULL,
    updated_at                  TEXT NOT NULL,
    last_notified_at            TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS volume_capture_readings (
    reading_id                   TEXT PRIMARY KEY,
    idempotency_key              TEXT NOT NULL UNIQUE,
    asset_id                     TEXT NOT NULL,
    filter_unit_id               TEXT NULL REFERENCES asset_filter_units(unit_id),
    meter_type                   TEXT NOT NULL CHECK (
        meter_type IN ('Mechanical_Register_m3', 'Digital_Totalizer_m3', 'Flow_Gauge')
    ),
    meter_serial_or_label        TEXT NOT NULL DEFAULT '',
    photo_uri                    TEXT NOT NULL,
    photo_remote_url             TEXT NULL,
    photo_sha256                 TEXT NULL,
    ocr_suggested_volume_m3      REAL NULL,
    ocr_confidence               REAL NULL,
    confirmed_volume_m3          REAL NOT NULL,
    captured_at_device           TEXT NOT NULL,
    monotonic_elapsed_ms         INTEGER NOT NULL,
    server_received_at           TEXT NOT NULL,
    clock_skew_seconds           REAL NULL,
    clock_skew_flagged           INTEGER NOT NULL DEFAULT 0,
    previous_reading_id          TEXT NULL REFERENCES volume_capture_readings(reading_id),
    previous_volume_m3           REAL NULL,
    delta_volume_m3              REAL NULL,
    elapsed_hours_since_prev     REAL NULL,
    derived_flow_rate_m3h        REAL NULL,
    is_meter_rollover_or_reset   INTEGER NOT NULL DEFAULT 0,
    verification_flag            TEXT NOT NULL CHECK (verification_flag IN ('Verified', 'Needs_Review')),
    anomaly_flags_json           TEXT NOT NULL DEFAULT '[]',
    turbidity_ntu                REAL NULL,
    influent_tss_mg_l            REAL NULL,
    influent_toc_mg_l            REAL NULL,
    influent_iron_mg_l           REAL NULL,
    influent_tds_ppm             REAL NULL,
    effluent_tds_ppm             REAL NULL,
    recorded_by_subject_id       TEXT NOT NULL,
    recorded_by_role             TEXT NOT NULL,
    device_id                    TEXT NULL
);

CREATE TABLE IF NOT EXISTS asset_channel_alerts (
    alert_id                     TEXT PRIMARY KEY,
    asset_id                     TEXT NOT NULL,
    filter_unit_id               TEXT NULL REFERENCES asset_filter_units(unit_id),
    reading_id                   TEXT NULL REFERENCES volume_capture_readings(reading_id),
    alert_type                   TEXT NOT NULL,
    severity                     TEXT NOT NULL CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    title                        TEXT NOT NULL,
    message                      TEXT NOT NULL,
    metrics_json                 TEXT NOT NULL DEFAULT '{}',
    created_at                   TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS job_cards (
    id                        TEXT PRIMARY KEY,
    job_card_no               TEXT NOT NULL UNIQUE,
    asset_id                  TEXT NULL,
    channel_id                TEXT NULL,
    channel_scope             TEXT NOT NULL DEFAULT 'ASSET',
    client_name               TEXT NOT NULL,
    erpnext_customer_id       TEXT NOT NULL,
    site_name                 TEXT NOT NULL DEFAULT '',
    site_location             TEXT NOT NULL,
    site_image_url            TEXT NULL,
    system_type               TEXT NOT NULL DEFAULT 'RO Plant',
    job_type                  TEXT NOT NULL,
    urgency                   TEXT NOT NULL DEFAULT 'Normal',
    status                    TEXT NOT NULL,
    assigned_technician       TEXT NOT NULL,
    assigned_technicians_json TEXT NOT NULL DEFAULT '[]',
    scheduled_at              TEXT NULL,
    device_id                 TEXT NULL,
    travel_milestones_json    TEXT NOT NULL DEFAULT '[]',
    pre_checklist_json           TEXT NOT NULL DEFAULT '[]',
    pre_checklist_recommendation TEXT NOT NULL DEFAULT '',
    post_checklist_json          TEXT NOT NULL DEFAULT '[]',
    post_checklist_recommendation TEXT NOT NULL DEFAULT '',
    timer_sessions_json       TEXT NOT NULL DEFAULT '[]',
    before_telemetry_json     TEXT NOT NULL DEFAULT '{}',
    after_telemetry_json      TEXT NOT NULL DEFAULT '{}',
    work_done_items_json      TEXT NOT NULL DEFAULT '[]',
    parts_used_json           TEXT NOT NULL DEFAULT '[]',
    billing_config_json       TEXT NOT NULL DEFAULT '{}',
    cost_breakdown_json       TEXT NOT NULL DEFAULT '{}',
    technician_signoff_json   TEXT NULL,
    client_signoff_json       TEXT NULL,
    idempotency_key           TEXT NOT NULL UNIQUE,
    device_timestamp          TEXT NULL,
    monotonic_elapsed_ms      INTEGER NULL,
    server_received_at        TEXT NOT NULL,
    clock_skew_seconds        REAL NULL,
    clock_skew_flagged        INTEGER NOT NULL DEFAULT 0,
    verification_status       TEXT NOT NULL DEFAULT 'Verified',
    erpnext_stock_entry_id    TEXT NULL,
    erpnext_sales_invoice_id  TEXT NULL,
    updated_at                TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS erpnext_stock_entries (
    stock_entry_id          TEXT PRIMARY KEY,
    job_card_id             TEXT NOT NULL UNIQUE REFERENCES job_cards(id),
    stock_entry_type        TEXT NOT NULL DEFAULT 'Material Issue',
    warehouse               TEXT NOT NULL DEFAULT 'Main Depot - PURV',
    payload_json            TEXT NOT NULL,
    synced_to_erpnext       INTEGER NOT NULL DEFAULT 0,
    server_created_at       TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS erpnext_sales_invoices (
    sales_invoice_id        TEXT PRIMARY KEY,
    job_card_id             TEXT NOT NULL UNIQUE REFERENCES job_cards(id),
    customer_id             TEXT NOT NULL,
    docstatus               INTEGER NOT NULL DEFAULT 0,
    grand_total             REAL NOT NULL DEFAULT 0.0,
    payload_json            TEXT NOT NULL,
    synced_to_erpnext       INTEGER NOT NULL DEFAULT 0,
    server_created_at       TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS asset_chat_channels (
    channel_id            TEXT PRIMARY KEY,
    channel_scope         TEXT NOT NULL DEFAULT 'ASSET' CHECK (channel_scope IN ('ASSET', 'JOB_CARD')),
    asset_id              TEXT NULL UNIQUE,
    job_card_id           TEXT NULL,
    job_card_no           TEXT NULL,
    channel_name          TEXT NOT NULL,
    site_name             TEXT NOT NULL DEFAULT '',
    system_type           TEXT NOT NULL DEFAULT 'Water System',
    assigned_members_json TEXT NOT NULL DEFAULT '[]',
    last_message_at       TEXT NULL,
    unread_alert_count    INTEGER NOT NULL DEFAULT 0,
    created_at            TEXT NOT NULL,
    updated_at            TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_chat_channels_last_msg
    ON asset_chat_channels (last_message_at DESC);

CREATE TABLE IF NOT EXISTS chat_messages (
    message_id              TEXT PRIMARY KEY,
    idempotency_key         TEXT NOT NULL UNIQUE,
    channel_id              TEXT NOT NULL REFERENCES asset_chat_channels(channel_id),
    asset_id                TEXT NULL,
    job_card_id             TEXT NULL,
    parent_message_id       TEXT NULL,
    sender_type             TEXT NOT NULL CHECK (
        sender_type IN ('HUMAN_TECH', 'HUMAN_OPERATOR', 'HUMAN_ADMIN', 'HUMAN_INVENTORY_MANAGER', 'ENGINE_PROGRAM')
    ),
    sender_id               TEXT NOT NULL,
    sender_name             TEXT NOT NULL,
    sender_role_badge       TEXT NOT NULL CHECK (
        sender_role_badge IN ('Tech', 'Operator', 'Admin', 'Inventory', 'Engine')
    ),
    message_kind            TEXT NOT NULL CHECK (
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
            'ASSET_COMMISSIONED_CARD',
            'TRAVEL_DEPARTED',
            'TRAVEL_ARRIVED',
            'TRANSPORT_COST_UPDATE',
            'PART_ORDER_LOCKED',
            'ADDITIONAL_PART_APPROVED',
            'ADDITIONAL_PART_ARRIVED',
            'WORK_DONE_LOCKED',
            'WORK_DONE_ORDER_REQUESTED',
            'WORK_DONE_ORDER_APPROVED',
            'WORK_DONE_PHOTO_COMPLETED'
        )
    ),
    body_text               TEXT NOT NULL DEFAULT '',
    attachment_url          TEXT NULL,
    attachment_local_uri    TEXT NULL,
    structured_payload_json TEXT NOT NULL DEFAULT '{}',
    occurred_at_device      TEXT NOT NULL,
    monotonic_elapsed_ms    INTEGER NOT NULL DEFAULT 0,
    server_received_at      TEXT NOT NULL,
    sync_status             TEXT NOT NULL DEFAULT 'Synced' CHECK (
        sync_status IN ('Synced', 'Queued_Offline', 'Clock_Skew_Flagged', 'Geo_Mismatch_Flagged')
    )
);

CREATE INDEX IF NOT EXISTS idx_chat_messages_channel_time
    ON chat_messages (channel_id, server_received_at DESC);

CREATE INDEX IF NOT EXISTS idx_chat_messages_job_card_time
    ON chat_messages (job_card_id, server_received_at ASC);

CREATE TABLE IF NOT EXISTS job_attachments (
    attachment_id         TEXT PRIMARY KEY,
    idempotency_key       TEXT NOT NULL UNIQUE,
    asset_id              TEXT NOT NULL,
    job_card_id           TEXT NULL,
    chat_message_id       TEXT NULL,
    uploaded_by_id        TEXT NOT NULL,
    uploaded_by_role      TEXT NOT NULL CHECK (
        uploaded_by_role IN ('Technician', 'Operator', 'Client_Signer', 'Admin', 'Inventory_Manager')
    ),
    photo_tag             TEXT NOT NULL DEFAULT 'General' CHECK (
        photo_tag IN (
            'Before_Work',
            'Fault_Evidence',
            'Part_Needed',
            'Work_In_Progress',
            'After_Work',
            'Meter_Reading',
            'Receipt',
            'General'
        )
    ),
    caption               TEXT NOT NULL DEFAULT '',
    local_file_uri        TEXT NULL,
    compressed_file_uri   TEXT NULL,
    remote_url            TEXT NOT NULL,
    thumbnail_url         TEXT NOT NULL,
    file_size_bytes       INTEGER NOT NULL DEFAULT 0,
    sha256_hash           TEXT NULL,
    visibility            TEXT NOT NULL DEFAULT 'Shared_Asset_Thread' CHECK (
        visibility IN ('Shared_Asset_Thread', 'Internal_Ops_Only')
    ),
    captured_at_device    TEXT NOT NULL,
    monotonic_elapsed_ms  INTEGER NOT NULL DEFAULT 0,
    server_received_at    TEXT NOT NULL,
    upload_status         TEXT NOT NULL DEFAULT 'Synced' CHECK (
        upload_status IN ('Queued', 'Uploading', 'Synced', 'Failed')
    )
);

CREATE INDEX IF NOT EXISTS idx_job_attachments_asset_time
    ON job_attachments (asset_id, captured_at_device DESC);

CREATE INDEX IF NOT EXISTS idx_job_attachments_job_card
    ON job_attachments (job_card_id, captured_at_device ASC);

CREATE TABLE IF NOT EXISTS inventory_part_requests (
    request_id                        TEXT PRIMARY KEY,
    idempotency_key                   TEXT NOT NULL UNIQUE,
    job_card_id                       TEXT NOT NULL,
    asset_id                          TEXT NOT NULL,
    chat_message_id                   TEXT NULL,
    requested_by_tech_id              TEXT NOT NULL,
    requested_by_name                 TEXT NOT NULL,
    urgency                           TEXT NOT NULL DEFAULT 'Immediate_On_Site' CHECK (
        urgency IN ('Immediate_On_Site', 'Next_Visit', 'Scheduled_Replacement')
    ),
    fulfillment_mode                  TEXT NOT NULL DEFAULT 'Tech_Pickup' CHECK (
        fulfillment_mode IN ('Tech_Pickup', 'Site_Dispatch')
    ),
    notes                             TEXT NOT NULL DEFAULT '',
    reference_photo_ids_json          TEXT NOT NULL DEFAULT '[]',
    status                            TEXT NOT NULL DEFAULT 'Pending_Inventory_Approval' CHECK (
        status IN (
            'Queued_Offline',
            'Pending_Inventory_Approval',
            'Approved',
            'Partially_Approved',
            'Ready_For_Pickup',
            'Dispatched',
            'Fulfilled_On_Job',
            'Rejected'
        )
    ),
    reviewed_by_inventory_manager_id  TEXT NULL,
    reviewed_at                       TEXT NULL,
    review_notes                      TEXT NOT NULL DEFAULT '',
    erpnext_material_request_id       TEXT NULL,
    erpnext_stock_entry_id            TEXT NULL,
    created_at_device                 TEXT NOT NULL,
    server_received_at                TEXT NOT NULL,
    updated_at                        TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_inventory_requests_status_time
    ON inventory_part_requests (status, server_received_at DESC);

CREATE INDEX IF NOT EXISTS idx_inventory_requests_job_card
    ON inventory_part_requests (job_card_id, server_received_at DESC);

CREATE TABLE IF NOT EXISTS inventory_request_lines (
    line_id                 TEXT PRIMARY KEY,
    request_id              TEXT NOT NULL REFERENCES inventory_part_requests(request_id) ON DELETE CASCADE,
    erpnext_item_code       TEXT NULL,
    item_name               TEXT NOT NULL,
    requested_qty           REAL NOT NULL CHECK (requested_qty > 0),
    approved_qty            REAL NULL CHECK (approved_qty IS NULL OR approved_qty >= 0),
    uom                     TEXT NOT NULL DEFAULT 'Nos',
    warehouse               TEXT NULL,
    unit_rate_hint          REAL NOT NULL DEFAULT 0.0,
    is_custom_unlisted_item INTEGER NOT NULL DEFAULT 0,
    coverage_hint           TEXT NOT NULL DEFAULT 'Billable' CHECK (
        coverage_hint IN ('Billable', 'Warranty', 'AMC', 'Goodwill')
    ),
    substituted_item_code   TEXT NULL,
    substitution_note       TEXT NOT NULL DEFAULT ''
);

CREATE INDEX IF NOT EXISTS idx_inventory_lines_request
    ON inventory_request_lines (request_id);

CREATE TABLE IF NOT EXISTS erpnext_material_requests (
    material_request_id     TEXT PRIMARY KEY,
    request_id              TEXT NOT NULL UNIQUE REFERENCES inventory_part_requests(request_id),
    job_card_id             TEXT NOT NULL,
    asset_id                TEXT NOT NULL,
    material_request_type   TEXT NOT NULL CHECK (
        material_request_type IN ('Material Issue', 'Material Transfer')
    ),
    set_warehouse           TEXT NOT NULL DEFAULT 'Main Depot - PURV',
    docstatus               INTEGER NOT NULL DEFAULT 1,
    payload_json            TEXT NOT NULL DEFAULT '{}',
    server_created_at       TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inventory_manager_notifications (
    notification_id         TEXT PRIMARY KEY,
    request_id              TEXT NOT NULL REFERENCES inventory_part_requests(request_id),
    asset_id                TEXT NOT NULL,
    job_card_id             TEXT NOT NULL,
    recipient_role          TEXT NOT NULL DEFAULT 'Inventory_Manager',
    title                   TEXT NOT NULL,
    summary                 TEXT NOT NULL,
    status                  TEXT NOT NULL DEFAULT 'UNREAD',
    created_at              TEXT NOT NULL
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
    site_lat                        REAL NOT NULL,
    site_lng                        REAL NOT NULL,
    geofence_radius_m               REAL NOT NULL DEFAULT 200.0,
    baseline_meter_reading_m3       REAL NOT NULL DEFAULT 0.0,
    baseline_meter_photo_uri        TEXT NULL,
    site_image_url                  TEXT NULL,
    currency                        TEXT NOT NULL DEFAULT 'KES',
    components_total_value          REAL NOT NULL DEFAULT 0.0,
    assembly_and_commissioning_cost REAL NOT NULL DEFAULT 0.0,
    total_asset_build_value         REAL NOT NULL DEFAULT 0.0,
    assembly_cost_lines_json        TEXT NOT NULL DEFAULT '[]',
    data_sheet_json                 TEXT NOT NULL DEFAULT '{}',
    allowed_contacts_json           TEXT NOT NULL DEFAULT '[]',
    status                          TEXT NOT NULL DEFAULT 'Draft' CHECK (
        status IN ('Draft', 'Commissioned', 'Archived')
    ),
    erpnext_bom_id                  TEXT NULL,
    erpnext_stock_entry_id          TEXT NULL,
    erpnext_asset_id                TEXT NULL,
    qr_token_id                     TEXT NULL,
    chat_channel_id                 TEXT NULL,
    commissioned_by                 TEXT NULL,
    commissioned_at                 TEXT NULL,
    created_at                      TEXT NOT NULL,
    updated_at                      TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_system_builds_status
    ON asset_system_builds (status, updated_at DESC);

CREATE TABLE IF NOT EXISTS asset_build_component_items (
    line_id                         TEXT PRIMARY KEY,
    build_id                        TEXT NOT NULL REFERENCES asset_system_builds(build_id) ON DELETE CASCADE,
    sort_order                      INTEGER NOT NULL DEFAULT 0,
    erpnext_item_code               TEXT NOT NULL,
    item_name                       TEXT NOT NULL,
    qty                             REAL NOT NULL CHECK (qty > 0),
    uom                             TEXT NOT NULL DEFAULT 'Nos',
    valuation_rate                  REAL NOT NULL DEFAULT 0.0 CHECK (valuation_rate >= 0),
    line_value                      REAL NOT NULL DEFAULT 0.0 CHECK (line_value >= 0),
    is_filter_consumable            INTEGER NOT NULL DEFAULT 0,
    technology_type                 TEXT NULL,
    rated_volume_capacity_m3        REAL NULL,
    rated_contaminant_load          REAL NULL,
    head_type                       TEXT NULL CHECK (head_type IS NULL OR head_type IN ('AUTOMATIC', 'MANUAL')),
    auto_schedule_mode              TEXT NULL CHECK (auto_schedule_mode IS NULL OR auto_schedule_mode IN ('DAILY', 'EVERY_N_DAYS')),
    auto_interval_days              INTEGER NULL,
    auto_cycles_per_interval        INTEGER NULL,
    operator_check_cadence          TEXT NULL CHECK (operator_check_cadence IS NULL OR operator_check_cadence IN ('WEEKLY', 'BI_WEEKLY')),
    backwash_volume_threshold_m3    REAL NULL,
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
    required                        INTEGER NOT NULL DEFAULT 1,
    chemical_name                   TEXT NULL,
    tank_capacity_liters            REAL NULL,
    low_level_alert_pct             REAL NULL,
    cadence                         TEXT NOT NULL DEFAULT 'DAILY',
    target_min                      REAL NULL,
    target_max                      REAL NULL,
    unit_label                      TEXT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_operator_checklist_asset
    ON asset_operator_checklist_items (asset_id, sort_order ASC);

CREATE TABLE IF NOT EXISTS asset_build_templates (
    template_id                     TEXT PRIMARY KEY,
    template_name                   TEXT NOT NULL UNIQUE,
    system_type                     TEXT NOT NULL,
    description                     TEXT NOT NULL DEFAULT '',
    template_payload_json           TEXT NOT NULL DEFAULT '{}',
    created_by                      TEXT NOT NULL DEFAULT 'admin',
    created_at                      TEXT NOT NULL,
    updated_at                      TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS operator_checklist_submissions (
    submission_id                   TEXT PRIMARY KEY,
    idempotency_key                 TEXT NOT NULL UNIQUE,
    asset_id                        TEXT NOT NULL,
    submitted_by_id                 TEXT NOT NULL,
    submitted_by_role               TEXT NOT NULL,
    responses_json                  TEXT NOT NULL DEFAULT '[]',
    low_chemical_alerts_json        TEXT NOT NULL DEFAULT '[]',
    device_timestamp                TEXT NOT NULL,
    server_received_at              TEXT NOT NULL
);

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
    photo_attachment_ids TEXT NULL,
    status               TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'ACKNOWLEDGED', 'DISPATCHED_TO_JOB_CARD', 'RESOLVED', 'CANCELLED')),
    job_card_id          TEXT NULL,
    resolution_notes     TEXT NULL,
    created_at           TEXT NOT NULL,
    updated_at           TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_service_requests_asset
    ON asset_service_requests (asset_id, status, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_asset_service_requests_status
    ON asset_service_requests (status, urgency, created_at DESC);

CREATE TABLE IF NOT EXISTS unified_additional_requests (
    request_id           TEXT PRIMARY KEY,
    idempotency_key      TEXT NOT NULL UNIQUE,
    job_card_id          TEXT NOT NULL,
    asset_id             TEXT NULL,
    requested_by_tech_id TEXT NOT NULL,
    reason               TEXT NOT NULL,
    work_items_json      TEXT NOT NULL DEFAULT '[]',
    part_items_json      TEXT NOT NULL DEFAULT '[]',
    transport_rate       REAL NULL,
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

CREATE TABLE IF NOT EXISTS realtime_events (
    event_seq                INTEGER PRIMARY KEY AUTOINCREMENT,
    event_id                 TEXT NOT NULL UNIQUE,
    event_type               TEXT NOT NULL CHECK (
        event_type IN (
            'JOB_CARD_CREATED',
            'JOB_CARD_ASSIGNED',
            'JOB_CARD_DELETED',
            'CHECKLIST_UPDATED',
            'BILLING_RULES_UPDATED',
            'CHANNEL_MESSAGE_CREATED',
            'SERVICE_REQUEST_CREATED',
            'SERVICE_REQUEST_UPDATED'
        )
    ),
    job_card_id              TEXT NULL,
    asset_id                 TEXT NULL,
    channel_id               TEXT NULL,
    target_technicians_json  TEXT NOT NULL DEFAULT '[]',
    payload_json             TEXT NOT NULL DEFAULT '{}',
    created_at               TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_realtime_events_seq
    ON realtime_events (event_seq ASC);
CREATE INDEX IF NOT EXISTS idx_realtime_events_job
    ON realtime_events (job_card_id, event_seq ASC);

CREATE TABLE IF NOT EXISTS stored_photos (
    photo_id          TEXT PRIMARY KEY,
    asset_id          TEXT NOT NULL,
    category          TEXT NOT NULL DEFAULT 'general',
    filename          TEXT NOT NULL,
    content_type      TEXT NOT NULL,
    file_size_bytes   INTEGER NOT NULL DEFAULT 0,
    sha256_hash       TEXT NOT NULL,
    storage_rel_path  TEXT NOT NULL,
    uploaded_by_id    TEXT NOT NULL,
    uploaded_by_role  TEXT NOT NULL,
    created_at        TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_stored_photos_asset
    ON stored_photos (asset_id, created_at DESC);

CREATE TABLE IF NOT EXISTS asset_data_sheets (
    datasheet_id      TEXT PRIMARY KEY,
    asset_id          TEXT NOT NULL,
    title             TEXT NOT NULL,
    filename          TEXT NOT NULL,
    content_type      TEXT NOT NULL,
    file_size_bytes   INTEGER NOT NULL DEFAULT 0,
    sha256_hash       TEXT NOT NULL,
    storage_rel_path  TEXT NOT NULL,
    uploaded_by_id    TEXT NOT NULL,
    uploaded_by_role  TEXT NOT NULL,
    created_at        TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_asset_data_sheets_asset
    ON asset_data_sheets (asset_id, created_at DESC);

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
    travel_id               TEXT NOT NULL REFERENCES travel_sessions(travel_id) ON DELETE CASCADE,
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
    created_at              TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_transport_receipts_travel
    ON transport_receipt_items (travel_id, created_at ASC);
CREATE INDEX IF NOT EXISTS idx_transport_receipts_job_card
    ON transport_receipt_items (job_card_id, created_at ASC);

CREATE TABLE IF NOT EXISTS job_part_order_items (
    part_order_line_id      TEXT PRIMARY KEY,
    idempotency_key         TEXT NOT NULL UNIQUE,
    job_card_id             TEXT NOT NULL REFERENCES job_cards(id) ON DELETE CASCADE,
    asset_id                TEXT NULL,
    origin_type             TEXT NOT NULL CHECK (origin_type IN ('PRE_DEPARTURE_BASELINE', 'ADDITIONAL_REQUESTED')),
    lock_state              TEXT NOT NULL DEFAULT 'DRAFT' CHECK (lock_state IN ('DRAFT', 'LOCKED_READ_ONLY')),
    approval_status         TEXT NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (approval_status IN ('NOT_REQUIRED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED')),
    erpnext_item_code       TEXT NOT NULL,
    item_name               TEXT NOT NULL,
    ordered_qty             REAL NULL CHECK (ordered_qty IS NULL OR ordered_qty >= 0),
    qty                     REAL NOT NULL CHECK (qty >= 0),
    uom                     TEXT NOT NULL DEFAULT 'Nos',
    erp_unit_price          REAL NOT NULL DEFAULT 0.0,
    dashboard_unit_price    REAL NOT NULL DEFAULT 0.0,
    is_billable             INTEGER NOT NULL DEFAULT 1,
    coverage_type           TEXT NOT NULL DEFAULT 'Billable' CHECK (coverage_type IN ('Billable', 'Warranty', 'AMC', 'Goodwill')),
    line_subtotal           REAL NOT NULL DEFAULT 0.0,
    photo_attachment_id     TEXT NULL,
    created_at_device       TEXT NOT NULL,
    approved_by_id          TEXT NULL,
    approved_at_server      TEXT NULL,
    rejection_reason        TEXT NULL,
    created_at              TEXT NOT NULL,
    updated_at              TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_part_order_job_card
    ON job_part_order_items (job_card_id, origin_type, created_at ASC);

CREATE TABLE IF NOT EXISTS additional_part_delivery_timers (
    delivery_timer_id       TEXT PRIMARY KEY,
    idempotency_key         TEXT NOT NULL UNIQUE,
    job_card_id             TEXT NOT NULL REFERENCES job_cards(id) ON DELETE CASCADE,
    part_order_line_id      TEXT NOT NULL REFERENCES job_part_order_items(part_order_line_id) ON DELETE CASCADE,
    asset_id                TEXT NULL,
    channel_id              TEXT NOT NULL,
    timer_status            TEXT NOT NULL DEFAULT 'PENDING_APPROVAL' CHECK (timer_status IN ('PENDING_APPROVAL', 'RUNNING_TO_SITE', 'ARRIVED_AT_SITE', 'CANCELLED')),
    started_at_device       TEXT NULL,
    started_monotonic_ms    INTEGER NULL,
    started_at_server       TEXT NULL,
    arrived_at_device       TEXT NULL,
    arrived_monotonic_ms    INTEGER NULL,
    arrived_at_server       TEXT NULL,
    elapsed_delivery_ms     INTEGER NOT NULL DEFAULT 0,
    site_lat                REAL NULL,
    site_lng                REAL NULL,
    geofence_radius_m       REAL NOT NULL DEFAULT 200.0,
    arrival_lat             REAL NULL,
    arrival_lng             REAL NULL,
    arrival_accuracy_m      REAL NULL,
    distance_to_site_m      REAL NULL,
    is_mock_location        INTEGER NOT NULL DEFAULT 0,
    site_geo_matched        INTEGER NOT NULL DEFAULT 0,
    geo_override_reason     TEXT NULL,
    geo_override_by         TEXT NULL,
    received_by_name        TEXT NULL,
    received_by_role_or_id  TEXT NULL,
    delivery_pricing_mode   TEXT NOT NULL DEFAULT 'PER_HOUR' CHECK (delivery_pricing_mode IN ('PER_HOUR', 'FLAT_PLUS_PER_HOUR', 'FIXED_FEE')),
    delivery_rate           REAL NOT NULL DEFAULT 1500.0,
    delivery_base_fee       REAL NOT NULL DEFAULT 0.0,
    delivery_billable_amount REAL NOT NULL DEFAULT 0.0,
    created_at              TEXT NOT NULL,
    updated_at              TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_delivery_timers_job_card
    ON additional_part_delivery_timers (job_card_id, timer_status, created_at ASC);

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
    linked_prompt_id             TEXT NULL,
    linked_filter_unit_id        TEXT NULL,
    created_at                   TEXT NOT NULL,
    updated_at                   TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_work_done_job_card
    ON job_work_done_items (job_card_id, origin_type, created_at ASC);

CREATE INDEX IF NOT EXISTS idx_work_done_approval_completion
    ON job_work_done_items (job_card_id, approval_status, completion_status);

CREATE INDEX IF NOT EXISTS idx_work_done_linked_prompt
    ON job_work_done_items (linked_prompt_id);

CREATE TABLE IF NOT EXISTS job_card_quotations (
    quote_id                TEXT PRIMARY KEY,
    quote_number            TEXT NOT NULL UNIQUE,
    job_card_id             TEXT NULL,
    job_card_no             TEXT NULL,
    asset_id                TEXT NULL,
    asset_name              TEXT NOT NULL DEFAULT '',
    customer_name           TEXT NOT NULL,
    erpnext_customer_id     TEXT NULL,
    site_name               TEXT NULL,
    site_location           TEXT NULL,
    job_type                TEXT NOT NULL DEFAULT '',
    printing_mode           TEXT NOT NULL DEFAULT 'ITEMIZED' CHECK (
        printing_mode IN ('ITEMIZED', 'PRICE_SENSITIVE_CLIENTS')
    ),
    subtotal_kes            REAL NOT NULL DEFAULT 0.0,
    tax_rate_pct            REAL NOT NULL DEFAULT 0.0,
    tax_amount_kes          REAL NOT NULL DEFAULT 0.0,
    discount_kes            REAL NOT NULL DEFAULT 0.0,
    grand_total_kes         REAL NOT NULL DEFAULT 0.0,
    valid_days              INTEGER NOT NULL DEFAULT 14,
    issued_at               TEXT NOT NULL,
    valid_until             TEXT NOT NULL,
    lpo_number              TEXT NOT NULL DEFAULT '',
    status                  TEXT NOT NULL DEFAULT 'SENT' CHECK (
        status IN ('SENT', 'FOLLOW_UP_ACTIVE', 'APPROVED', 'DECLINED', 'EXPIRED')
    ),
    follow_up_outcome       TEXT NOT NULL DEFAULT 'PENDING_CALL',
    client_feedback         TEXT NOT NULL DEFAULT '',
    next_reminder_at        TEXT NULL,
    contact_name            TEXT NOT NULL DEFAULT '',
    contact_phone           TEXT NOT NULL DEFAULT '',
    feedback_history_json   TEXT NOT NULL DEFAULT '[]',
    request_payload_json    TEXT NOT NULL DEFAULT '{}',
    created_at              TEXT NOT NULL,
    updated_at              TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_job_card_quotations_valid_until
    ON job_card_quotations (status, valid_until ASC);

CREATE INDEX IF NOT EXISTS idx_job_card_quotations_job_card
    ON job_card_quotations (job_card_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS legacy_client_assets (
    legacy_client_id            TEXT PRIMARY KEY,
    source_exported_at          TEXT NULL,
    source_user_id              TEXT NOT NULL DEFAULT '',
    client_name                 TEXT NOT NULL,
    contact_name                TEXT NOT NULL DEFAULT '',
    primary_phone               TEXT NOT NULL DEFAULT '',
    secondary_phone             TEXT NOT NULL DEFAULT '',
    raw_phone                   TEXT NOT NULL DEFAULT '',
    site_location               TEXT NOT NULL DEFAULT 'Pending',
    raw_machine_type            TEXT NOT NULL DEFAULT '',
    normalized_system_type      TEXT NOT NULL DEFAULT 'Custom System',
    capacity_lph                INTEGER NULL,
    duplicate_group_key         TEXT NOT NULL DEFAULT '',
    latest_service_date         TEXT NULL,
    next_due_date               TEXT NULL,
    latest_service_summary      TEXT NOT NULL DEFAULT '',
    latest_machine_report       TEXT NOT NULL DEFAULT '',
    open_recommendation_text    TEXT NOT NULL DEFAULT '',
    has_open_fault              INTEGER NOT NULL DEFAULT 0,
    pending_balance_kes         REAL NOT NULL DEFAULT 0.0,
    service_count               INTEGER NOT NULL DEFAULT 0,
    data_quality_flags_json     TEXT NOT NULL DEFAULT '[]',
    follow_up_status            TEXT NOT NULL DEFAULT 'OPEN' CHECK (
        follow_up_status IN (
            'OPEN',
            'FOLLOW_UP_ACTIVE',
            'DEFERRED',
            'DECLINED',
            'JOB_CARD_CREATED',
            'RESOLVED'
        )
    ),
    follow_up_outcome           TEXT NOT NULL DEFAULT 'PENDING_CALL',
    client_feedback             TEXT NOT NULL DEFAULT '',
    next_reminder_at            TEXT NULL,
    feedback_history_json       TEXT NOT NULL DEFAULT '[]',
    linked_job_card_id          TEXT NULL,
    linked_job_card_no          TEXT NULL,
    promoted_asset_id           TEXT NULL,
    source_created_at           TEXT NULL,
    source_updated_at           TEXT NULL,
    imported_at                 TEXT NOT NULL,
    updated_at                  TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_legacy_client_assets_due
    ON legacy_client_assets (follow_up_status, next_due_date ASC);

CREATE INDEX IF NOT EXISTS idx_legacy_client_assets_dup
    ON legacy_client_assets (duplicate_group_key);

CREATE TABLE IF NOT EXISTS legacy_service_records (
    record_id                   TEXT PRIMARY KEY,
    legacy_client_id            TEXT NOT NULL REFERENCES legacy_client_assets(legacy_client_id) ON DELETE CASCADE,
    source_service_id           TEXT NOT NULL DEFAULT '',
    service_date                TEXT NULL,
    due_date                    TEXT NULL,
    raw_service_date            TEXT NOT NULL DEFAULT '',
    raw_due_date                TEXT NOT NULL DEFAULT '',
    date_repaired               INTEGER NOT NULL DEFAULT 0,
    date_repair_note            TEXT NOT NULL DEFAULT '',
    components_changed          TEXT NOT NULL DEFAULT '',
    last_service_done           TEXT NOT NULL DEFAULT '',
    machine_report              TEXT NOT NULL DEFAULT '',
    extracted_telemetry_json    TEXT NOT NULL DEFAULT '{}',
    total_amount                REAL NOT NULL DEFAULT 0.0,
    amount_paid                 REAL NOT NULL DEFAULT 0.0,
    amount_due                  REAL NOT NULL DEFAULT 0.0,
    payment_status              TEXT NOT NULL DEFAULT 'Paid',
    created_at                  TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_legacy_service_records_client
    ON legacy_service_records (legacy_client_id, service_date DESC);

CREATE TABLE IF NOT EXISTS erpnext_integration_settings (
    id                      INTEGER PRIMARY KEY CHECK (id = 1),
    base_url                TEXT NOT NULL DEFAULT '',
    api_email               TEXT NOT NULL DEFAULT '',
    api_password_encrypted  TEXT NOT NULL DEFAULT '',
    enabled                 INTEGER NOT NULL DEFAULT 0,
    auto_push_on_events     INTEGER NOT NULL DEFAULT 1,
    default_company         TEXT NOT NULL DEFAULT '',
    default_warehouse       TEXT NOT NULL DEFAULT 'Main Depot - PURV',
    default_price_list      TEXT NOT NULL DEFAULT 'Standard Selling',
    sync_items_catalog      INTEGER NOT NULL DEFAULT 1,
    sync_customers          INTEGER NOT NULL DEFAULT 1,
    sync_stock_entries      INTEGER NOT NULL DEFAULT 1,
    sync_sales_invoices     INTEGER NOT NULL DEFAULT 1,
    sync_material_requests  INTEGER NOT NULL DEFAULT 1,
    sync_assets_and_boms    INTEGER NOT NULL DEFAULT 1,
    last_test_at            TEXT NULL,
    last_test_status        TEXT NOT NULL DEFAULT 'NEVER_TESTED',
    last_test_message       TEXT NOT NULL DEFAULT '',
    last_verified_user      TEXT NULL,
    last_sync_at            TEXT NULL,
    last_sync_status        TEXT NOT NULL DEFAULT 'NEVER_SYNCED',
    last_sync_summary_json  TEXT NOT NULL DEFAULT '{}',
    updated_at              TEXT NOT NULL,
    updated_by              TEXT NOT NULL DEFAULT 'system'
);

CREATE TABLE IF NOT EXISTS erpnext_synced_items (
    item_code               TEXT PRIMARY KEY,
    item_name               TEXT NOT NULL,
    item_group              TEXT NOT NULL DEFAULT '',
    uom                     TEXT NOT NULL DEFAULT 'Nos',
    standard_rate           REAL NOT NULL DEFAULT 0.0,
    valuation_rate          REAL NOT NULL DEFAULT 0.0,
    is_stock_item           INTEGER NOT NULL DEFAULT 1,
    disabled                INTEGER NOT NULL DEFAULT 0,
    description             TEXT NOT NULL DEFAULT '',
    raw_json                TEXT NOT NULL DEFAULT '{}',
    synced_at               TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS erpnext_synced_customers (
    customer_id             TEXT PRIMARY KEY,
    customer_name           TEXT NOT NULL,
    customer_group          TEXT NOT NULL DEFAULT '',
    territory               TEXT NOT NULL DEFAULT '',
    mobile_no               TEXT NOT NULL DEFAULT '',
    email_id                TEXT NOT NULL DEFAULT '',
    disabled                INTEGER NOT NULL DEFAULT 0,
    raw_json                TEXT NOT NULL DEFAULT '{}',
    synced_at               TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS erpnext_sync_logs (
    log_id                  TEXT PRIMARY KEY,
    action                  TEXT NOT NULL,
    direction               TEXT NOT NULL DEFAULT 'BIDIRECTIONAL',
    status                  TEXT NOT NULL,
    pulled_items            INTEGER NOT NULL DEFAULT 0,
    pulled_customers        INTEGER NOT NULL DEFAULT 0,
    pushed_documents        INTEGER NOT NULL DEFAULT 0,
    failed_documents        INTEGER NOT NULL DEFAULT 0,
    message                 TEXT NOT NULL DEFAULT '',
    details_json            TEXT NOT NULL DEFAULT '{}',
    triggered_by            TEXT NOT NULL DEFAULT 'dashboard_admin',
    started_at              TEXT NOT NULL,
    finished_at             TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_erpnext_sync_logs_time
    ON erpnext_sync_logs (started_at DESC);

CREATE TABLE IF NOT EXISTS otp_delivery_settings (
    id                          INTEGER PRIMARY KEY CHECK (id = 1),
    sms_enabled                 INTEGER NOT NULL DEFAULT 0,
    sms_provider                TEXT NOT NULL DEFAULT 'africas_talking',
    sms_api_url                 TEXT NOT NULL DEFAULT '',
    sms_username_or_sid         TEXT NOT NULL DEFAULT '',
    sms_api_key_encrypted       TEXT NOT NULL DEFAULT '',
    sms_sender_id               TEXT NOT NULL DEFAULT 'PURVEYOR',
    sms_sandbox                 INTEGER NOT NULL DEFAULT 0,
    sms_last_test_at            TEXT NULL,
    sms_last_test_status        TEXT NOT NULL DEFAULT 'NEVER_TESTED',
    sms_last_test_message       TEXT NOT NULL DEFAULT '',
    email_enabled               INTEGER NOT NULL DEFAULT 0,
    email_provider              TEXT NOT NULL DEFAULT 'smtp',
    email_api_url               TEXT NOT NULL DEFAULT '',
    email_smtp_host             TEXT NOT NULL DEFAULT '',
    email_smtp_port             INTEGER NOT NULL DEFAULT 587,
    email_smtp_use_tls          INTEGER NOT NULL DEFAULT 1,
    email_username              TEXT NOT NULL DEFAULT '',
    email_secret_encrypted      TEXT NOT NULL DEFAULT '',
    email_from_address          TEXT NOT NULL DEFAULT '',
    email_from_name             TEXT NOT NULL DEFAULT 'Purveyor Operations',
    email_last_test_at          TEXT NULL,
    email_last_test_status      TEXT NOT NULL DEFAULT 'NEVER_TESTED',
    email_last_test_message     TEXT NOT NULL DEFAULT '',
    allow_test_generator        INTEGER NOT NULL DEFAULT 1,
    sandbox_approved_contacts_json TEXT NOT NULL DEFAULT '[]',
    otp_template_sms            TEXT NOT NULL DEFAULT 'Purveyor verification code for {asset_id}: {otp}. Valid for {ttl_minutes} min. Do not share.',
    otp_template_email_subject  TEXT NOT NULL DEFAULT 'Purveyor Operator Login Code ({asset_id})',
    updated_at                  TEXT NULL,
    updated_by                  TEXT NOT NULL DEFAULT 'dashboard_admin'
);

CREATE TABLE IF NOT EXISTS sandbox_otp_codes (
    sandbox_id          TEXT PRIMARY KEY,
    contact_normalized  TEXT NOT NULL,
    contact_display     TEXT NOT NULL DEFAULT '',
    asset_id            TEXT NULL,
    otp_hash            TEXT NOT NULL,
    is_consumed         INTEGER NOT NULL DEFAULT 0,
    expires_at          TEXT NOT NULL,
    created_by          TEXT NOT NULL DEFAULT 'dashboard_admin',
    created_at          TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sandbox_otp_contact_active
    ON sandbox_otp_codes (contact_normalized, is_consumed, expires_at DESC);

CREATE TABLE IF NOT EXISTS otp_delivery_logs (
    log_id                      TEXT PRIMARY KEY,
    channel                     TEXT NOT NULL,
    provider                    TEXT NOT NULL,
    recipient_masked            TEXT NOT NULL,
    asset_id                    TEXT NULL,
    challenge_id                TEXT NULL,
    purpose                     TEXT NOT NULL DEFAULT 'OPERATOR_LOGIN',
    status                      TEXT NOT NULL,
    provider_message_id         TEXT NULL,
    latency_ms                  INTEGER NOT NULL DEFAULT 0,
    message                     TEXT NOT NULL DEFAULT '',
    triggered_by                TEXT NOT NULL DEFAULT 'system',
    created_at                  TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_otp_delivery_logs_time
    ON otp_delivery_logs (created_at DESC);

CREATE TABLE IF NOT EXISTS ro_plant_health_state (
    asset_id                            TEXT PRIMARY KEY,
    site_name                           TEXT NOT NULL DEFAULT 'Demo plant',
    rated_capacity_lph                  REAL NOT NULL DEFAULT 1000.0,
    latest_product_lph                  REAL NOT NULL DEFAULT 985.0,
    cartridge_delta_p_bar               REAL NOT NULL DEFAULT 0.85,
    multimedia_delta_p_bar              REAL NOT NULL DEFAULT 0.25,
    membrane_rejection_pct              REAL NOT NULL DEFAULT 98.0,
    normalized_flow_decline_pct         REAL NOT NULL DEFAULT 4.0,
    carbon_remaining_days               INTEGER NOT NULL DEFAULT 21,
    chlorine_mg_l                       REAL NULL,
    resin_remaining_days                INTEGER NOT NULL DEFAULT 150,
    hardness_mg_l                       REAL NOT NULL DEFAULT 2.0,
    antiscalant_liters                  REAL NOT NULL DEFAULT 12.0,
    antiscalant_tank_capacity_liters    REAL NOT NULL DEFAULT 50.0,
    antiscalant_daily_usage_liters      REAL NOT NULL DEFAULT 2.0,
    regeneration_salt_kg                REAL NOT NULL DEFAULT 15.0,
    regeneration_salt_capacity_kg       REAL NOT NULL DEFAULT 125.0,
    regeneration_salt_daily_usage_kg    REAL NOT NULL DEFAULT 5.0,
    uv_lamp_hours_used                  REAL NOT NULL DEFAULT 3240.0,
    uv_lamp_rated_hours                 REAL NOT NULL DEFAULT 9000.0,
    is_simulated_baseline               INTEGER NOT NULL DEFAULT 1,
    updated_at                          TEXT NOT NULL,
    updated_by                          TEXT NOT NULL DEFAULT 'system'
);

CREATE TABLE IF NOT EXISTS ro_shift_readings (
    reading_id                  TEXT PRIMARY KEY,
    idempotency_key             TEXT UNIQUE NULL,
    asset_id                    TEXT NOT NULL,
    date_iso                    TEXT NOT NULL,
    shift_code                  TEXT NOT NULL CHECK (shift_code IN ('AM', 'PM')),
    filter_inlet_bar            REAL NOT NULL,
    filter_outlet_bar           REAL NOT NULL,
    ro_inlet_bar                REAL NOT NULL,
    ro_reject_bar               REAL NOT NULL,
    product_lph                 REAL NOT NULL,
    reject_lph                  REAL NOT NULL,
    feed_conductivity_us_cm     REAL NOT NULL,
    product_conductivity_us_cm  REAL NOT NULL,
    temp_c                      REAL NOT NULL,
    chemical_pct                REAL NOT NULL,
    hardness_mg_l               REAL NOT NULL,
    chlorine_mg_l               REAL NULL,
    leaks_detected              INTEGER NOT NULL DEFAULT 0,
    operator_name               TEXT NOT NULL DEFAULT 'Operator',
    filter_delta_p_bar          REAL NOT NULL,
    ro_delta_p_bar              REAL NOT NULL,
    recovery_pct                REAL NOT NULL,
    rejection_pct               REAL NOT NULL,
    normalized_flow_decline_pct REAL NOT NULL,
    validation_warnings_json    TEXT NOT NULL DEFAULT '[]',
    recorded_at                 TEXT NOT NULL,
    synced_at                   TEXT NOT NULL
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
    condition_review_required   INTEGER NOT NULL DEFAULT 0,
    updated_at                  TEXT NOT NULL,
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
    created_at                  TEXT NOT NULL,
    updated_at                  TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_ro_major_service_asset_date
    ON ro_major_service_history (asset_id, date_iso DESC);
"""


class PurveyorDatabase:
    """Thread-safe repository backing all Purveyor auth, geo, time, and audit tables."""

    def __init__(self, db_path: str = ":memory:") -> None:
        self._lock = threading.RLock()
        self._conn = sqlite3.connect(db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            self._conn.execute("PRAGMA foreign_keys = ON;")
            if db_path != ":memory:":
                self._conn.execute("PRAGMA journal_mode = WAL;")
            self._conn.executescript(SQLITE_SCHEMA)
            self._ensure_sqlite_migrations()
            self._conn.commit()

    def _ensure_sqlite_migrations(self) -> None:
        """Idempotently adds newer columns/indexes to existing on-disk SQLite databases."""
        def _existing_cols(table: str) -> set[str]:
            rows = self._conn.execute(f"PRAGMA table_info({table})").fetchall()
            return {str(r["name"]) for r in rows}

        tech_cols = _existing_cols("technician_accounts")
        if "profile_photo_url" not in tech_cols:
            self._conn.execute("ALTER TABLE technician_accounts ADD COLUMN profile_photo_url TEXT NULL")

        build_cols = _existing_cols("asset_system_builds")
        if "site_image_url" not in build_cols:
            self._conn.execute("ALTER TABLE asset_system_builds ADD COLUMN site_image_url TEXT NULL")

        jc_cols = _existing_cols("job_cards")
        for col, ddl in (
            ("channel_id", "TEXT NULL"),
            ("channel_scope", "TEXT NOT NULL DEFAULT 'ASSET'"),
            ("billing_config_json", "TEXT NOT NULL DEFAULT '{}'"),
            ("assigned_technicians_json", "TEXT NOT NULL DEFAULT '[]'"),
            ("scheduled_at", "TEXT NULL"),
            ("pre_checklist_recommendation", "TEXT NOT NULL DEFAULT ''"),
            ("post_checklist_recommendation", "TEXT NOT NULL DEFAULT ''"),
            ("site_image_url", "TEXT NULL"),
        ):
            if col not in jc_cols:
                self._conn.execute(f"ALTER TABLE job_cards ADD COLUMN {col} {ddl}")

        ch_cols = _existing_cols("asset_chat_channels")
        for col, ddl in (
            ("channel_scope", "TEXT NOT NULL DEFAULT 'ASSET'"),
            ("job_card_id", "TEXT NULL"),
            ("job_card_no", "TEXT NULL"),
            ("assigned_members_json", "TEXT NOT NULL DEFAULT '[]'"),
        ):
            if col not in ch_cols:
                self._conn.execute(f"ALTER TABLE asset_chat_channels ADD COLUMN {col} {ddl}")

        prompt_cols = _existing_cols("admin_action_prompts")
        for col, ddl in (
            ("follow_up_outcome", "TEXT NOT NULL DEFAULT 'PENDING_CALL'"),
            ("client_feedback", "TEXT NOT NULL DEFAULT ''"),
            ("next_reminder_at", "TEXT NULL"),
            ("contact_name", "TEXT NOT NULL DEFAULT ''"),
            ("contact_phone", "TEXT NOT NULL DEFAULT ''"),
            ("feedback_history_json", "TEXT NOT NULL DEFAULT '[]'"),
        ):
            if col not in prompt_cols:
                self._conn.execute(f"ALTER TABLE admin_action_prompts ADD COLUMN {col} {ddl}")

        wd_cols = _existing_cols("job_work_done_items")
        for col, ddl in (
            ("linked_prompt_id", "TEXT NULL"),
            ("linked_filter_unit_id", "TEXT NULL"),
        ):
            if col not in wd_cols:
                self._conn.execute(f"ALTER TABLE job_work_done_items ADD COLUMN {col} {ddl}")
        self._conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_work_done_linked_prompt ON job_work_done_items (linked_prompt_id)"
        )

        self._conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_chat_channels_scope ON asset_chat_channels (channel_scope, job_card_id)"
        )

        mr_cols = _existing_cols("erpnext_material_requests")
        if "synced_to_erpnext" not in mr_cols:
            self._conn.execute("ALTER TABLE erpnext_material_requests ADD COLUMN synced_to_erpnext INTEGER NOT NULL DEFAULT 0")
        if "erpnext_doc_name" not in mr_cols:
            self._conn.execute("ALTER TABLE erpnext_material_requests ADD COLUMN erpnext_doc_name TEXT NULL")

        se_cols = _existing_cols("erpnext_stock_entries")
        if "erpnext_doc_name" not in se_cols:
            self._conn.execute("ALTER TABLE erpnext_stock_entries ADD COLUMN erpnext_doc_name TEXT NULL")

        si_cols = _existing_cols("erpnext_sales_invoices")
        if "erpnext_doc_name" not in si_cols:
            self._conn.execute("ALTER TABLE erpnext_sales_invoices ADD COLUMN erpnext_doc_name TEXT NULL")

        sess_cols = _existing_cols("auth_sessions")
        if "qr_token_id" not in sess_cols:
            self._conn.execute("ALTER TABLE auth_sessions ADD COLUMN qr_token_id TEXT NULL")
        if "absolute_expires_at" not in sess_cols:
            self._conn.execute("ALTER TABLE auth_sessions ADD COLUMN absolute_expires_at TEXT NULL")
        self._conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_auth_sessions_qr_token ON auth_sessions (qr_token_id)"
        )
        self._conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_qr_otp_challenges_lookup ON qr_otp_challenges (qr_token_id, contact, server_created_at)"
        )

        # Upgrade legacy chat_messages table if CHECK constraint lacks newer travel or part-order card kinds
        cm_row = self._conn.execute(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'chat_messages'"
        ).fetchone()
        if cm_row and cm_row["sql"] and (
            "TRAVEL_DEPARTED" not in str(cm_row["sql"])
            or "PART_ORDER_LOCKED" not in str(cm_row["sql"])
            or "WORK_DONE_PHOTO_COMPLETED" not in str(cm_row["sql"])
        ):
            self._conn.execute("PRAGMA foreign_keys = OFF;")
            try:
                self._conn.executescript(
                    """
                    CREATE TABLE chat_messages_v2 (
                        message_id              TEXT PRIMARY KEY,
                        idempotency_key         TEXT NOT NULL UNIQUE,
                        channel_id              TEXT NOT NULL REFERENCES asset_chat_channels(channel_id),
                        asset_id                TEXT NULL,
                        job_card_id             TEXT NULL,
                        parent_message_id       TEXT NULL,
                        sender_type             TEXT NOT NULL CHECK (
                            sender_type IN ('HUMAN_TECH', 'HUMAN_OPERATOR', 'HUMAN_ADMIN', 'HUMAN_INVENTORY_MANAGER', 'ENGINE_PROGRAM')
                        ),
                        sender_id               TEXT NOT NULL,
                        sender_name             TEXT NOT NULL,
                        sender_role_badge       TEXT NOT NULL CHECK (
                            sender_role_badge IN ('Tech', 'Operator', 'Admin', 'Inventory', 'Engine')
                        ),
                        message_kind            TEXT NOT NULL CHECK (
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
                                'ASSET_COMMISSIONED_CARD',
                                'TRAVEL_DEPARTED',
                                'TRAVEL_ARRIVED',
                                'TRANSPORT_COST_UPDATE',
                                'PART_ORDER_LOCKED',
                                'ADDITIONAL_PART_APPROVED',
                                'ADDITIONAL_PART_ARRIVED',
                                'WORK_DONE_LOCKED',
                                'WORK_DONE_ORDER_REQUESTED',
                                'WORK_DONE_ORDER_APPROVED',
                                'WORK_DONE_PHOTO_COMPLETED'
                            )
                        ),
                        body_text               TEXT NOT NULL DEFAULT '',
                        attachment_url          TEXT NULL,
                        attachment_local_uri    TEXT NULL,
                        structured_payload_json TEXT NOT NULL DEFAULT '{}',
                        occurred_at_device      TEXT NOT NULL,
                        monotonic_elapsed_ms    INTEGER NOT NULL DEFAULT 0,
                        server_received_at      TEXT NOT NULL,
                        sync_status             TEXT NOT NULL DEFAULT 'Synced' CHECK (
                            sync_status IN ('Synced', 'Queued_Offline', 'Clock_Skew_Flagged', 'Geo_Mismatch_Flagged')
                        )
                    );
                    INSERT INTO chat_messages_v2 SELECT * FROM chat_messages;
                    DROP TABLE chat_messages;
                    ALTER TABLE chat_messages_v2 RENAME TO chat_messages;
                    CREATE INDEX IF NOT EXISTS idx_chat_messages_channel_time
                        ON chat_messages (channel_id, server_received_at DESC);
                    CREATE INDEX IF NOT EXISTS idx_chat_messages_job_card_time
                        ON chat_messages (job_card_id, server_received_at ASC);
                    """
                )
            finally:
                self._conn.execute("PRAGMA foreign_keys = ON;")

        # Upgrade legacy realtime_events table if CHECK constraint lacks JOB_CARD_DELETED
        re_row = self._conn.execute(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'realtime_events'"
        ).fetchone()
        if re_row and re_row["sql"] and "JOB_CARD_DELETED" not in str(re_row["sql"]):
            self._conn.execute("PRAGMA foreign_keys = OFF;")
            try:
                self._conn.executescript(
                    """
                    CREATE TABLE realtime_events_v2 (
                        event_seq                INTEGER PRIMARY KEY AUTOINCREMENT,
                        event_id                 TEXT NOT NULL UNIQUE,
                        event_type               TEXT NOT NULL CHECK (
                            event_type IN (
                                'JOB_CARD_CREATED',
                                'JOB_CARD_ASSIGNED',
                                'JOB_CARD_DELETED',
                                'CHECKLIST_UPDATED',
                                'BILLING_RULES_UPDATED',
                                'CHANNEL_MESSAGE_CREATED',
                                'SERVICE_REQUEST_CREATED',
                                'SERVICE_REQUEST_UPDATED'
                            )
                        ),
                        job_card_id              TEXT NULL,
                        asset_id                 TEXT NULL,
                        channel_id               TEXT NULL,
                        target_technicians_json  TEXT NOT NULL DEFAULT '[]',
                        payload_json             TEXT NOT NULL DEFAULT '{}',
                        created_at               TEXT NOT NULL
                    );
                    INSERT INTO realtime_events_v2 (
                        event_seq, event_id, event_type, job_card_id, asset_id,
                        channel_id, target_technicians_json, payload_json, created_at
                    )
                    SELECT
                        event_seq, event_id, event_type, job_card_id, asset_id,
                        channel_id, target_technicians_json, payload_json, created_at
                    FROM realtime_events;
                    DROP TABLE realtime_events;
                    ALTER TABLE realtime_events_v2 RENAME TO realtime_events;
                    CREATE INDEX IF NOT EXISTS idx_realtime_events_seq
                        ON realtime_events (event_seq ASC);
                    CREATE INDEX IF NOT EXISTS idx_realtime_events_job
                        ON realtime_events (job_card_id, event_seq ASC);
                    """
                )
            finally:
                self._conn.execute("PRAGMA foreign_keys = ON;")

        # Upgrade legacy job_part_order_items table to support ordered_qty and qty >= 0
        poi_row = self._conn.execute(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'job_part_order_items'"
        ).fetchone()
        if poi_row and poi_row["sql"] and (
            "ordered_qty" not in str(poi_row["sql"])
            or "qty > 0" in str(poi_row["sql"])
        ):
            has_ordered_col = "ordered_qty" in _existing_cols("job_part_order_items")
            ordered_select = "ordered_qty" if has_ordered_col else "qty"
            self._conn.execute("PRAGMA foreign_keys = OFF;")
            try:
                self._conn.executescript(
                    f"""
                    CREATE TABLE job_part_order_items_v2 (
                        part_order_line_id      TEXT PRIMARY KEY,
                        idempotency_key         TEXT NOT NULL UNIQUE,
                        job_card_id             TEXT NOT NULL REFERENCES job_cards(id) ON DELETE CASCADE,
                        asset_id                TEXT NULL,
                        origin_type             TEXT NOT NULL CHECK (origin_type IN ('PRE_DEPARTURE_BASELINE', 'ADDITIONAL_REQUESTED')),
                        lock_state              TEXT NOT NULL DEFAULT 'DRAFT' CHECK (lock_state IN ('DRAFT', 'LOCKED_READ_ONLY')),
                        approval_status         TEXT NOT NULL DEFAULT 'NOT_REQUIRED' CHECK (approval_status IN ('NOT_REQUIRED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED')),
                        erpnext_item_code       TEXT NOT NULL,
                        item_name               TEXT NOT NULL,
                        ordered_qty             REAL NULL CHECK (ordered_qty IS NULL OR ordered_qty >= 0),
                        qty                     REAL NOT NULL CHECK (qty >= 0),
                        uom                     TEXT NOT NULL DEFAULT 'Nos',
                        erp_unit_price          REAL NOT NULL DEFAULT 0.0,
                        dashboard_unit_price    REAL NOT NULL DEFAULT 0.0,
                        is_billable             INTEGER NOT NULL DEFAULT 1,
                        coverage_type           TEXT NOT NULL DEFAULT 'Billable' CHECK (coverage_type IN ('Billable', 'Warranty', 'AMC', 'Goodwill')),
                        line_subtotal           REAL NOT NULL DEFAULT 0.0,
                        photo_attachment_id     TEXT NULL,
                        created_at_device       TEXT NOT NULL,
                        approved_by_id          TEXT NULL,
                        approved_at_server      TEXT NULL,
                        rejection_reason        TEXT NULL,
                        created_at              TEXT NOT NULL,
                        updated_at              TEXT NOT NULL
                    );
                    INSERT INTO job_part_order_items_v2 (
                        part_order_line_id, idempotency_key, job_card_id, asset_id,
                        origin_type, lock_state, approval_status,
                        erpnext_item_code, item_name, ordered_qty, qty, uom,
                        erp_unit_price, dashboard_unit_price, is_billable, coverage_type, line_subtotal,
                        photo_attachment_id, created_at_device, approved_by_id, approved_at_server,
                        rejection_reason, created_at, updated_at
                    )
                    SELECT
                        part_order_line_id, idempotency_key, job_card_id, asset_id,
                        origin_type, lock_state, approval_status,
                        erpnext_item_code, item_name, {ordered_select}, qty, uom,
                        erp_unit_price, dashboard_unit_price, is_billable, coverage_type, line_subtotal,
                        photo_attachment_id, created_at_device, approved_by_id, approved_at_server,
                        rejection_reason, created_at, updated_at
                    FROM job_part_order_items;
                    DROP TABLE job_part_order_items;
                    ALTER TABLE job_part_order_items_v2 RENAME TO job_part_order_items;
                    CREATE INDEX IF NOT EXISTS idx_part_order_job_card
                        ON job_part_order_items (job_card_id, origin_type, created_at ASC);
                    """
                )
            finally:
                self._conn.execute("PRAGMA foreign_keys = ON;")

        otp_settings_cols = _existing_cols("otp_delivery_settings")
        if "sandbox_approved_contacts_json" not in otp_settings_cols:
            self._conn.execute(
                "ALTER TABLE otp_delivery_settings ADD COLUMN sandbox_approved_contacts_json TEXT NOT NULL DEFAULT '[]'"
            )

        # Upgrade legacy qr_otp_challenges table if CHECK constraint lacks 'sandbox_app' or sandbox_id column
        qr_chal_row = self._conn.execute(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'qr_otp_challenges'"
        ).fetchone()
        if qr_chal_row and qr_chal_row["sql"] and "sandbox_app" not in str(qr_chal_row["sql"]):
            has_sandbox_col = "sandbox_id" in _existing_cols("qr_otp_challenges")
            sandbox_select = "sandbox_id" if has_sandbox_col else "NULL"
            self._conn.execute("PRAGMA foreign_keys = OFF;")
            try:
                self._conn.executescript(
                    f"""
                    CREATE TABLE qr_otp_challenges_v2 (
                        challenge_id        TEXT PRIMARY KEY,
                        qr_token_id         TEXT NOT NULL REFERENCES asset_qr_access(qr_token_id),
                        asset_id            TEXT NOT NULL,
                        contact             TEXT NOT NULL,
                        contact_name        TEXT NOT NULL,
                        role                TEXT NOT NULL CHECK (role IN ('Operator', 'Client_Signer')),
                        channel             TEXT NOT NULL CHECK (channel IN ('sms', 'email', 'magic_link', 'sandbox_app')),
                        otp_hash            TEXT NOT NULL,
                        sandbox_id          TEXT NULL,
                        is_consumed         INTEGER NOT NULL DEFAULT 0,
                        attempts            INTEGER NOT NULL DEFAULT 0,
                        expires_at          TEXT NOT NULL,
                        server_created_at   TEXT NOT NULL
                    );
                    INSERT INTO qr_otp_challenges_v2 (
                        challenge_id, qr_token_id, asset_id, contact, contact_name, role,
                        channel, otp_hash, sandbox_id, is_consumed, attempts, expires_at, server_created_at
                    )
                    SELECT
                        challenge_id, qr_token_id, asset_id, contact, contact_name, role,
                        channel, otp_hash, {sandbox_select}, is_consumed, attempts, expires_at, server_created_at
                    FROM qr_otp_challenges;
                    DROP TABLE qr_otp_challenges;
                    ALTER TABLE qr_otp_challenges_v2 RENAME TO qr_otp_challenges;
                    CREATE INDEX IF NOT EXISTS idx_qr_otp_challenges_lookup
                        ON qr_otp_challenges (qr_token_id, contact, server_created_at);
                    """
                )
            finally:
                self._conn.execute("PRAGMA foreign_keys = ON;")
        else:
            qr_chal_cols = _existing_cols("qr_otp_challenges")
            if "sandbox_id" not in qr_chal_cols:
                self._conn.execute("ALTER TABLE qr_otp_challenges ADD COLUMN sandbox_id TEXT NULL")

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    # --- Technician Accounts ---

    def create_technician(
        self,
        technician_id: str,
        username: str,
        full_name: str,
        password_hash: str,
        created_at: datetime,
        role: str = "Technician",
        profile_photo_url: Optional[str] = None,
    ) -> dict[str, Any]:
        with self._lock:
            normalized_photo = (profile_photo_url or "").strip() or None
            self._conn.execute(
                """
                INSERT INTO technician_accounts (
                    technician_id, username, full_name, password_hash, role, profile_photo_url, is_active, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, 1, ?)
                """,
                (technician_id, username, full_name, password_hash, role, normalized_photo, to_iso(created_at)),
            )
            self._conn.commit()
            return self.get_technician_by_username(username)  # type: ignore[return-value]

    def get_technician_by_username(self, username: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM technician_accounts WHERE username = ?", (username,)
            ).fetchone()
            return dict(row) if row else None

    def get_technician_by_id(self, technician_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM technician_accounts WHERE technician_id = ?", (technician_id,)
            ).fetchone()
            return dict(row) if row else None

    def list_technicians(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT technician_id, username, full_name, role, profile_photo_url, is_active, created_at
                FROM technician_accounts
                ORDER BY created_at DESC
                """
            ).fetchall()
            out = []
            for r in rows:
                d = dict(r)
                d["is_active"] = bool(d["is_active"])
                out.append(d)
            return out

    def update_technician(
        self,
        technician_id: str,
        *,
        full_name: Optional[str] = None,
        role: Optional[str] = None,
        is_active: Optional[bool] = None,
        password_hash: Optional[str] = None,
        profile_photo_url: Optional[str] = None,
        clear_profile_photo: bool = False,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            updates: list[str] = []
            params: list[Any] = []
            if full_name is not None:
                updates.append("full_name = ?")
                params.append(full_name)
            if role is not None:
                updates.append("role = ?")
                params.append(role)
            if is_active is not None:
                updates.append("is_active = ?")
                params.append(1 if is_active else 0)
            if password_hash is not None:
                updates.append("password_hash = ?")
                params.append(password_hash)
            if clear_profile_photo:
                updates.append("profile_photo_url = NULL")
            elif profile_photo_url is not None:
                normalized_photo = profile_photo_url.strip() or None
                updates.append("profile_photo_url = ?")
                params.append(normalized_photo)
            if updates:
                params.append(technician_id)
                self._conn.execute(
                    f"UPDATE technician_accounts SET {', '.join(updates)} WHERE technician_id = ?",
                    tuple(params),
                )
                self._conn.commit()
            row = self._conn.execute(
                """
                SELECT technician_id, username, full_name, role, profile_photo_url, is_active, created_at
                FROM technician_accounts
                WHERE technician_id = ?
                """,
                (technician_id,),
            ).fetchone()
            if not row:
                return None
            d = dict(row)
            d["is_active"] = bool(d["is_active"])
            return d

    def list_devices(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM registered_devices ORDER BY registered_at DESC"
            ).fetchall()
            return [dict(r) for r in rows]

    # --- RegisteredDevice ---

    def upsert_device(
        self,
        device_id: str,
        device_label: str,
        assigned_technician: str,
        platform: str,
        app_version: str,
        status: str,
        registered_at: datetime,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO registered_devices
                    (device_id, device_label, assigned_technician, platform, app_version, status, registered_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(device_id) DO UPDATE SET
                    device_label = excluded.device_label,
                    assigned_technician = excluded.assigned_technician,
                    app_version = excluded.app_version,
                    status = excluded.status
                """,
                (device_id, device_label, assigned_technician, platform, app_version, status, to_iso(registered_at)),
            )
            self._conn.commit()
            return self.get_device(device_id)  # type: ignore[return-value]

    def get_device(self, device_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM registered_devices WHERE device_id = ?", (device_id,)
            ).fetchone()
            return dict(row) if row else None

    def update_device_status(
        self,
        device_id: str,
        status: str,
        revoked_at: Optional[datetime] = None,
        revoked_reason: Optional[str] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            self._conn.execute(
                """
                UPDATE registered_devices
                SET status = ?, revoked_at = ?, revoked_reason = ?
                WHERE device_id = ?
                """,
                (status, to_iso(revoked_at), revoked_reason, device_id),
            )
            self._conn.commit()
            return self.get_device(device_id)

    def update_device_last_seen(
        self,
        device_id: str,
        last_seen_at: datetime,
        lat: float,
        lng: float,
        app_version: Optional[str] = None,
    ) -> None:
        with self._lock:
            if app_version:
                self._conn.execute(
                    """
                    UPDATE registered_devices
                    SET last_seen_at = ?, last_lat = ?, last_lng = ?, app_version = ?
                    WHERE device_id = ?
                    """,
                    (to_iso(last_seen_at), lat, lng, app_version, device_id),
                )
            else:
                self._conn.execute(
                    """
                    UPDATE registered_devices
                    SET last_seen_at = ?, last_lat = ?, last_lng = ?
                    WHERE device_id = ?
                    """,
                    (to_iso(last_seen_at), lat, lng, device_id),
                )
            self._conn.commit()

    # --- AssetQrAccess ---

    def create_asset_qr_access(
        self,
        qr_token_id: str,
        asset_id: str,
        site_name: str,
        site_lat: float,
        site_lng: float,
        geofence_radius_m: float,
        allowed_contacts: list[dict[str, Any]],
        is_active: bool,
        expires_at: Optional[datetime],
        created_at: datetime,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO asset_qr_access
                    (qr_token_id, asset_id, site_name, site_lat, site_lng, geofence_radius_m,
                     allowed_contacts, is_active, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    qr_token_id,
                    asset_id,
                    site_name,
                    site_lat,
                    site_lng,
                    geofence_radius_m,
                    json.dumps(allowed_contacts),
                    1 if is_active else 0,
                    to_iso(expires_at),
                    to_iso(created_at),
                ),
            )
            self._conn.commit()
            return self.get_asset_qr_access(qr_token_id)  # type: ignore[return-value]

    def get_asset_qr_access(self, qr_token_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_qr_access WHERE qr_token_id = ?", (qr_token_id,)
            ).fetchone()
            if not row:
                return None
            result = dict(row)
            result["allowed_contacts"] = json.loads(result["allowed_contacts"])
            result["is_active"] = bool(result["is_active"])
            return result

    def get_asset_qr_by_asset_id(self, asset_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_qr_access WHERE asset_id = ? AND is_active = 1 ORDER BY created_at DESC LIMIT 1",
                (asset_id,),
            ).fetchone()
            if not row:
                return None
            result = dict(row)
            result["allowed_contacts"] = json.loads(result["allowed_contacts"])
            result["is_active"] = bool(result["is_active"])
            return result

    def list_asset_qr_access(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM asset_qr_access ORDER BY created_at DESC"
            ).fetchall()
            out = []
            for row in rows:
                d = dict(row)
                raw_contacts = d.get("allowed_contacts")
                if isinstance(raw_contacts, str):
                    try:
                        parsed = json.loads(raw_contacts or "[]")
                    except Exception:
                        parsed = []
                elif isinstance(raw_contacts, list):
                    parsed = raw_contacts
                else:
                    parsed = []
                d["allowed_contacts"] = parsed if isinstance(parsed, list) else []
                d["is_active"] = bool(d.get("is_active"))
                out.append(d)
            return out

    def update_asset_qr_contacts(
        self,
        qr_token_id: str,
        allowed_contacts: list[dict[str, Any]],
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            self._conn.execute(
                "UPDATE asset_qr_access SET allowed_contacts = ? WHERE qr_token_id = ?",
                (json.dumps(allowed_contacts), qr_token_id),
            )
            self._conn.commit()
            return self.get_asset_qr_access(qr_token_id)

    def update_asset_geofence_by_asset_id(
        self,
        asset_id: str,
        site_lat: float,
        site_lng: float,
        geofence_radius_m: float,
        site_name: Optional[str] = None,
    ) -> dict[str, Any]:
        """Updates geofence coordinates across asset_qr_access, asset_system_builds, and active scoped sessions."""
        clean_asset = str(asset_id).strip()
        clean_site = site_name.strip() if site_name and site_name.strip() else None
        with self._lock:
            if clean_site:
                qr_cur = self._conn.execute(
                    """
                    UPDATE asset_qr_access
                    SET site_lat = ?, site_lng = ?, geofence_radius_m = ?, site_name = ?
                    WHERE asset_id = ? AND is_active = 1
                    """,
                    (float(site_lat), float(site_lng), float(geofence_radius_m), clean_site, clean_asset),
                )
                build_cur = self._conn.execute(
                    """
                    UPDATE asset_system_builds
                    SET site_lat = ?, site_lng = ?, geofence_radius_m = ?, site_name = ?
                    WHERE asset_id = ?
                    """,
                    (float(site_lat), float(site_lng), float(geofence_radius_m), clean_site, clean_asset),
                )
            else:
                qr_cur = self._conn.execute(
                    """
                    UPDATE asset_qr_access
                    SET site_lat = ?, site_lng = ?, geofence_radius_m = ?
                    WHERE asset_id = ? AND is_active = 1
                    """,
                    (float(site_lat), float(site_lng), float(geofence_radius_m), clean_asset),
                )
                build_cur = self._conn.execute(
                    """
                    UPDATE asset_system_builds
                    SET site_lat = ?, site_lng = ?, geofence_radius_m = ?
                    WHERE asset_id = ?
                    """,
                    (float(site_lat), float(site_lng), float(geofence_radius_m), clean_asset),
                )
            sess_cur = self._conn.execute(
                """
                UPDATE auth_sessions
                SET bound_lat = ?, bound_lng = ?, geofence_radius_m = ?
                WHERE scoped_asset_id = ? AND is_revoked = 0
                """,
                (float(site_lat), float(site_lng), float(geofence_radius_m), clean_asset),
            )
            self._conn.commit()
            return {
                "asset_id": clean_asset,
                "qr_access": self.get_asset_qr_by_asset_id(clean_asset),
                "updated_qr_rows": qr_cur.rowcount,
                "updated_build_rows": build_cur.rowcount,
                "updated_session_rows": sess_cur.rowcount,
            }

    def set_asset_qr_active(self, qr_token_id: str, is_active: bool) -> Optional[dict[str, Any]]:
        with self._lock:
            self._conn.execute(
                "UPDATE asset_qr_access SET is_active = ? WHERE qr_token_id = ?",
                (1 if is_active else 0, qr_token_id),
            )
            if not is_active:
                self._conn.execute(
                    "UPDATE qr_otp_challenges SET is_consumed = 1 WHERE qr_token_id = ? AND is_consumed = 0",
                    (qr_token_id,),
                )
            self._conn.commit()
            return self.get_asset_qr_access(qr_token_id)

    def rotate_asset_qr_token(
        self,
        old_qr_token_id: str,
        new_qr_token_id: str,
        now: datetime,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            existing = self.get_asset_qr_access(old_qr_token_id)
            if not existing:
                return None
            self._conn.execute(
                "UPDATE asset_qr_access SET is_active = 0 WHERE qr_token_id = ?",
                (old_qr_token_id,),
            )
            self._conn.execute(
                "UPDATE qr_otp_challenges SET is_consumed = 1 WHERE qr_token_id = ? AND is_consumed = 0",
                (old_qr_token_id,),
            )
            self._conn.execute(
                """
                INSERT INTO asset_qr_access
                    (qr_token_id, asset_id, site_name, site_lat, site_lng, geofence_radius_m,
                     allowed_contacts, is_active, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                """,
                (
                    new_qr_token_id,
                    existing["asset_id"],
                    existing["site_name"],
                    existing["site_lat"],
                    existing["site_lng"],
                    existing["geofence_radius_m"],
                    json.dumps(existing["allowed_contacts"]),
                    existing.get("expires_at"),
                    to_iso(now),
                ),
            )
            self._conn.commit()
            return self.get_asset_qr_access(new_qr_token_id)

    # --- OTP Challenges ---

    def create_otp_challenge(
        self,
        challenge_id: str,
        qr_token_id: str,
        asset_id: str,
        contact: str,
        contact_name: str,
        role: str,
        channel: str,
        otp_hash: str,
        expires_at: datetime,
        server_created_at: datetime,
        sandbox_id: Optional[str] = None,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO qr_otp_challenges
                    (challenge_id, qr_token_id, asset_id, contact, contact_name, role,
                     channel, otp_hash, sandbox_id, is_consumed, attempts, expires_at, server_created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?)
                """,
                (
                    challenge_id,
                    qr_token_id,
                    asset_id,
                    contact,
                    contact_name,
                    role,
                    channel,
                    otp_hash,
                    sandbox_id,
                    to_iso(expires_at),
                    to_iso(server_created_at),
                ),
            )
            self._conn.commit()
            return self.get_otp_challenge(challenge_id)  # type: ignore[return-value]

    def get_otp_challenge(self, challenge_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM qr_otp_challenges WHERE challenge_id = ?", (challenge_id,)
            ).fetchone()
            if not row:
                return None
            result = dict(row)
            result["is_consumed"] = bool(result["is_consumed"])
            return result

    def get_latest_active_sandbox_challenge(
        self,
        qr_token_id: str,
        contact: str,
        now: datetime,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM qr_otp_challenges
                WHERE qr_token_id = ? AND contact = ? AND channel = 'sandbox_app' AND is_consumed = 0
                ORDER BY server_created_at DESC
                LIMIT 5
                """,
                (qr_token_id, contact),
            ).fetchall()
            for r in rows:
                d = dict(r)
                d["is_consumed"] = bool(d["is_consumed"])
                exp = from_iso(d.get("expires_at"))
                if exp is None or now < exp:
                    return d
            return None

    def invalidate_unconsumed_sandbox_otps(self, contact_normalized: str) -> int:
        with self._lock:
            cur = self._conn.execute(
                """
                UPDATE sandbox_otp_codes
                SET is_consumed = 1
                WHERE contact_normalized = ? AND is_consumed = 0
                """,
                (contact_normalized,),
            )
            self._conn.commit()
            return cur.rowcount

    def create_sandbox_otp(
        self,
        sandbox_id: str,
        contact_normalized: str,
        contact_display: str,
        otp_hash: str,
        expires_at: datetime,
        created_by: str,
        created_at: datetime,
        asset_id: Optional[str] = None,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO sandbox_otp_codes (
                    sandbox_id, contact_normalized, contact_display, asset_id,
                    otp_hash, is_consumed, expires_at, created_by, created_at
                ) VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?)
                """,
                (
                    sandbox_id,
                    contact_normalized,
                    contact_display,
                    asset_id,
                    otp_hash,
                    to_iso(expires_at),
                    created_by,
                    to_iso(created_at),
                ),
            )
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM sandbox_otp_codes WHERE sandbox_id = ?", (sandbox_id,)
            ).fetchone()
            out = dict(row)  # type: ignore[arg-type]
            out["is_consumed"] = bool(out["is_consumed"])
            return out

    def get_active_sandbox_otp_for_contact(
        self,
        contact_normalized: str,
        now: datetime,
        asset_id: Optional[str] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM sandbox_otp_codes
                WHERE contact_normalized = ? AND is_consumed = 0
                ORDER BY created_at DESC
                LIMIT 10
                """,
                (contact_normalized,),
            ).fetchall()
            for r in rows:
                d = dict(r)
                d["is_consumed"] = bool(d["is_consumed"])
                exp = from_iso(d.get("expires_at"))
                if exp is not None and now >= exp:
                    continue
                row_asset = d.get("asset_id")
                if row_asset and asset_id and row_asset != asset_id:
                    continue
                return d
            return None

    def consume_sandbox_otp(self, sandbox_id: str) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE sandbox_otp_codes SET is_consumed = 1 WHERE sandbox_id = ?",
                (sandbox_id,),
            )
            self._conn.commit()

    def invalidate_unconsumed_otp_challenges(self, qr_token_id: str, contact: str) -> int:
        with self._lock:
            cur = self._conn.execute(
                """
                UPDATE qr_otp_challenges
                SET is_consumed = 1
                WHERE qr_token_id = ? AND contact = ? AND is_consumed = 0
                """,
                (qr_token_id, contact),
            )
            self._conn.commit()
            return cur.rowcount

    def list_recent_otp_challenges(
        self,
        qr_token_id: str,
        contact: str,
        since: datetime,
    ) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM qr_otp_challenges
                WHERE qr_token_id = ? AND contact = ? AND server_created_at >= ?
                ORDER BY server_created_at DESC
                """,
                (qr_token_id, contact, to_iso(since)),
            ).fetchall()
            out = []
            for r in rows:
                d = dict(r)
                d["is_consumed"] = bool(d["is_consumed"])
                out.append(d)
            return out

    def verify_and_consume_otp_atomic(
        self,
        challenge_id: str,
        candidate_hash: str,
        now: datetime,
        max_attempts: int,
    ) -> tuple[str, Optional[dict[str, Any]]]:
        """Atomically verifies OTP hash in constant time, enforces attempt cap, and consumes on match."""
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM qr_otp_challenges WHERE challenge_id = ?", (challenge_id,)
            ).fetchone()
            if not row or bool(row["is_consumed"]):
                return ("INVALID_CHALLENGE", None)
            challenge = dict(row)
            challenge["is_consumed"] = bool(challenge["is_consumed"])
            challenge_exp = from_iso(challenge["expires_at"])
            if challenge_exp and now >= challenge_exp:
                return ("OTP_EXPIRED", challenge)
            if int(challenge["attempts"]) >= max_attempts:
                return ("OTP_TOO_MANY_ATTEMPTS", challenge)

            if not hmac.compare_digest(candidate_hash, str(challenge["otp_hash"])):
                self._conn.execute(
                    "UPDATE qr_otp_challenges SET attempts = attempts + 1 WHERE challenge_id = ?",
                    (challenge_id,),
                )
                self._conn.commit()
                challenge["attempts"] = int(challenge["attempts"]) + 1
                return ("INVALID_OTP", challenge)

            self._conn.execute(
                "UPDATE qr_otp_challenges SET is_consumed = 1 WHERE challenge_id = ?",
                (challenge_id,),
            )
            self._conn.commit()
            challenge["is_consumed"] = True
            return ("OK", challenge)

    def increment_otp_attempts(self, challenge_id: str) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE qr_otp_challenges SET attempts = attempts + 1 WHERE challenge_id = ?",
                (challenge_id,),
            )
            self._conn.commit()

    def consume_otp_challenge(self, challenge_id: str) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE qr_otp_challenges SET is_consumed = 1 WHERE challenge_id = ?",
                (challenge_id,),
            )
            self._conn.commit()

    # --- AuthSession & RefreshTokenRecord ---

    def create_session(
        self,
        session_id: str,
        subject_type: str,
        subject_id: str,
        role: str,
        device_id: Optional[str],
        scoped_asset_id: Optional[str],
        bound_lat: Optional[float],
        bound_lng: Optional[float],
        geofence_radius_m: Optional[float],
        last_verified_lat: Optional[float],
        last_verified_lng: Optional[float],
        expires_at: datetime,
        server_created_at: datetime,
        qr_token_id: Optional[str] = None,
        absolute_expires_at: Optional[datetime] = None,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO auth_sessions
                    (session_id, subject_type, subject_id, role, device_id, scoped_asset_id, qr_token_id,
                     bound_lat, bound_lng, geofence_radius_m, last_verified_lat, last_verified_lng,
                     is_revoked, expires_at, absolute_expires_at, last_refreshed_at, server_created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?)
                """,
                (
                    session_id,
                    subject_type,
                    subject_id,
                    role,
                    device_id,
                    scoped_asset_id,
                    qr_token_id,
                    bound_lat,
                    bound_lng,
                    geofence_radius_m,
                    last_verified_lat,
                    last_verified_lng,
                    to_iso(expires_at),
                    to_iso(absolute_expires_at),
                    to_iso(server_created_at),
                    to_iso(server_created_at),
                ),
            )
            self._conn.commit()
            return self.get_session(session_id)  # type: ignore[return-value]

    def get_session(self, session_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM auth_sessions WHERE session_id = ?", (session_id,)
            ).fetchone()
            if not row:
                return None
            result = dict(row)
            result["is_revoked"] = bool(result["is_revoked"])
            return result

    def update_session_refresh(
        self,
        session_id: str,
        last_refreshed_at: datetime,
        last_verified_lat: float,
        last_verified_lng: float,
    ) -> None:
        with self._lock:
            self._conn.execute(
                """
                UPDATE auth_sessions
                SET last_refreshed_at = ?, last_verified_lat = ?, last_verified_lng = ?
                WHERE session_id = ?
                """,
                (to_iso(last_refreshed_at), last_verified_lat, last_verified_lng, session_id),
            )
            self._conn.commit()

    def revoke_session(self, session_id: str, reason: str) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE auth_sessions SET is_revoked = 1, revoked_reason = ? WHERE session_id = ?",
                (reason, session_id),
            )
            self._conn.execute(
                "UPDATE refresh_token_records SET is_revoked = 1 WHERE session_id = ?",
                (session_id,),
            )
            self._conn.commit()

    def revoke_all_sessions_for_device(self, device_id: str, reason: str) -> int:
        with self._lock:
            cur = self._conn.execute(
                "SELECT session_id FROM auth_sessions WHERE device_id = ? AND is_revoked = 0",
                (device_id,),
            )
            session_ids = [row["session_id"] for row in cur.fetchall()]
            self._conn.execute(
                "UPDATE auth_sessions SET is_revoked = 1, revoked_reason = ? WHERE device_id = ?",
                (reason, device_id),
            )
            for sid in session_ids:
                self._conn.execute(
                    "UPDATE refresh_token_records SET is_revoked = 1 WHERE session_id = ?",
                    (sid,),
                )
            self._conn.commit()
            return len(session_ids)

    def revoke_all_sessions_for_subject(self, subject_id: str, reason: str) -> int:
        with self._lock:
            cur = self._conn.execute(
                "SELECT session_id FROM auth_sessions WHERE subject_id = ? AND is_revoked = 0",
                (subject_id,),
            )
            session_ids = [row["session_id"] for row in cur.fetchall()]
            self._conn.execute(
                "UPDATE auth_sessions SET is_revoked = 1, revoked_reason = ? WHERE subject_id = ?",
                (reason, subject_id),
            )
            for sid in session_ids:
                self._conn.execute(
                    "UPDATE refresh_token_records SET is_revoked = 1 WHERE session_id = ?",
                    (sid,),
                )
            self._conn.commit()
            return len(session_ids)

    def revoke_all_sessions_for_qr_token(
        self,
        qr_token_id: str,
        reason: str,
        asset_id: Optional[str] = None,
    ) -> int:
        """Revokes all active Operator/Client_Signer sessions bound to a QR token (or legacy asset sessions)."""
        with self._lock:
            if asset_id:
                cur = self._conn.execute(
                    """
                    SELECT session_id FROM auth_sessions
                    WHERE is_revoked = 0
                      AND (
                          qr_token_id = ?
                          OR (qr_token_id IS NULL AND scoped_asset_id = ? AND subject_type IN ('Operator', 'Client_Signer'))
                      )
                    """,
                    (qr_token_id, asset_id),
                )
            else:
                cur = self._conn.execute(
                    "SELECT session_id FROM auth_sessions WHERE qr_token_id = ? AND is_revoked = 0",
                    (qr_token_id,),
                )
            session_ids = [row["session_id"] for row in cur.fetchall()]
            for sid in session_ids:
                self._conn.execute(
                    "UPDATE auth_sessions SET is_revoked = 1, revoked_reason = ? WHERE session_id = ?",
                    (reason, sid),
                )
                self._conn.execute(
                    "UPDATE refresh_token_records SET is_revoked = 1 WHERE session_id = ?",
                    (sid,),
                )
            self._conn.commit()
            return len(session_ids)

    def revoke_all_sessions_for_qr_contact(
        self,
        asset_id: str,
        normalized_contacts: set[str],
        reason: str,
        qr_token_id: Optional[str] = None,
    ) -> int:
        """Revokes all active QR-scoped sessions for a removed contact on an asset."""
        if not normalized_contacts:
            return 0
        with self._lock:
            if qr_token_id:
                rows = self._conn.execute(
                    """
                    SELECT session_id, subject_id FROM auth_sessions
                    WHERE is_revoked = 0
                      AND subject_type IN ('Operator', 'Client_Signer')
                      AND (qr_token_id = ? OR scoped_asset_id = ?)
                    """,
                    (qr_token_id, asset_id),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    """
                    SELECT session_id, subject_id FROM auth_sessions
                    WHERE is_revoked = 0
                      AND subject_type IN ('Operator', 'Client_Signer')
                      AND scoped_asset_id = ?
                    """,
                    (asset_id,),
                ).fetchall()
            session_ids = [
                row["session_id"]
                for row in rows
                if normalize_contact_identifier(row["subject_id"]) in normalized_contacts
            ]
            for sid in session_ids:
                self._conn.execute(
                    "UPDATE auth_sessions SET is_revoked = 1, revoked_reason = ? WHERE session_id = ?",
                    (reason, sid),
                )
                self._conn.execute(
                    "UPDATE refresh_token_records SET is_revoked = 1 WHERE session_id = ?",
                    (sid,),
                )
            self._conn.commit()
            return len(session_ids)

    def list_active_sessions(self, now: datetime) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM auth_sessions
                WHERE is_revoked = 0 AND expires_at > ?
                ORDER BY server_created_at DESC
                """,
                (to_iso(now),),
            ).fetchall()
            return [dict(r) for r in rows]

    def count_recent_security_flags(self, since: datetime) -> int:
        with self._lock:
            row = self._conn.execute(
                """
                SELECT COUNT(*) AS cnt
                FROM time_and_geo_audit_logs
                WHERE action_type IN ('GEO_MISMATCH', 'CLOCK_SKEW_FLAGGED')
                  AND server_received_at >= ?
                """,
                (to_iso(since),),
            ).fetchone()
            return int(row["cnt"]) if row else 0

    def create_refresh_token(
        self,
        token_id: str,
        token_family_id: str,
        session_id: str,
        refresh_token_hash: str,
        parent_token_id: Optional[str],
        expires_at: datetime,
        last_verified_lat: Optional[float],
        last_verified_lng: Optional[float],
        server_created_at: datetime,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO refresh_token_records
                    (token_id, token_family_id, session_id, refresh_token_hash, parent_token_id,
                     is_used, is_revoked, expires_at, last_verified_lat, last_verified_lng, server_created_at)
                VALUES (?, ?, ?, ?, ?, 0, 0, ?, ?, ?, ?)
                """,
                (
                    token_id,
                    token_family_id,
                    session_id,
                    refresh_token_hash,
                    parent_token_id,
                    to_iso(expires_at),
                    last_verified_lat,
                    last_verified_lng,
                    to_iso(server_created_at),
                ),
            )
            self._conn.commit()
            return self.get_refresh_token_by_hash(refresh_token_hash)  # type: ignore[return-value]

    def get_refresh_token_by_hash(self, refresh_token_hash: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM refresh_token_records WHERE refresh_token_hash = ?",
                (refresh_token_hash,),
            ).fetchone()
            if not row:
                return None
            result = dict(row)
            result["is_used"] = bool(result["is_used"])
            result["is_revoked"] = bool(result["is_revoked"])
            return result

    def mark_refresh_token_used(self, token_id: str, used_at: datetime) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE refresh_token_records SET is_used = 1, used_at = ? WHERE token_id = ?",
                (to_iso(used_at), token_id),
            )
            self._conn.commit()

    def revoke_token_family(self, token_family_id: str, session_id: str, reason: str) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE refresh_token_records SET is_revoked = 1 WHERE token_family_id = ?",
                (token_family_id,),
            )
            self._conn.execute(
                "UPDATE auth_sessions SET is_revoked = 1, revoked_reason = ? WHERE session_id = ?",
                (reason, session_id),
            )
            self._conn.commit()

    # --- Immutable TimeAndGeoAuditLog ---

    def append_audit_log(
        self,
        event_id: str,
        idempotency_key: str,
        session_id: Optional[str],
        subject_id: str,
        role: str,
        device_id: Optional[str],
        asset_id: Optional[str],
        action_type: str,
        device_timestamp: Optional[datetime],
        monotonic_offset_ms: Optional[int],
        server_received_at: datetime,
        clock_skew_seconds: Optional[float],
        lat: Optional[float],
        lng: Optional[float],
        accuracy_m: Optional[float],
        distance_from_site_m: Optional[float],
        within_geofence: Optional[bool],
        is_mock_location: bool,
        verification_status: str,
        metadata: Optional[dict[str, Any]] = None,
    ) -> dict[str, Any]:
        with self._lock:
            existing = self._conn.execute(
                "SELECT * FROM time_and_geo_audit_logs WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            if existing:
                return self._deserialize_audit(dict(existing))

            self._conn.execute(
                """
                INSERT INTO time_and_geo_audit_logs
                    (event_id, idempotency_key, session_id, subject_id, role, device_id, asset_id,
                     action_type, device_timestamp, monotonic_offset_ms, server_received_at,
                     clock_skew_seconds, lat, lng, accuracy_m, distance_from_site_m,
                     within_geofence, is_mock_location, verification_status, metadata_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    event_id,
                    idempotency_key,
                    session_id,
                    subject_id,
                    role,
                    device_id,
                    asset_id,
                    action_type,
                    to_iso(device_timestamp),
                    monotonic_offset_ms,
                    to_iso(server_received_at),
                    clock_skew_seconds,
                    lat,
                    lng,
                    accuracy_m,
                    distance_from_site_m,
                    None if within_geofence is None else (1 if within_geofence else 0),
                    1 if is_mock_location else 0,
                    verification_status,
                    json.dumps(metadata or {}),
                ),
            )
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM time_and_geo_audit_logs WHERE event_id = ?", (event_id,)
            ).fetchone()
            return self._deserialize_audit(dict(row))

    def list_audit_logs(
        self,
        session_id: Optional[str] = None,
        asset_id: Optional[str] = None,
        action_type: Optional[str] = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if session_id:
            clauses.append("session_id = ?")
            params.append(session_id)
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if action_type:
            clauses.append("action_type = ?")
            params.append(action_type)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(limit)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM time_and_geo_audit_logs {where} ORDER BY server_received_at DESC LIMIT ?",
                params,
            ).fetchall()
            return [self._deserialize_audit(dict(r)) for r in rows]

    @staticmethod
    def _deserialize_audit(row: dict[str, Any]) -> dict[str, Any]:
        row["within_geofence"] = None if row["within_geofence"] is None else bool(row["within_geofence"])
        row["is_mock_location"] = bool(row["is_mock_location"])
        row["metadata"] = json.loads(row.pop("metadata_json", "{}"))
        return row

    # --- Operational Events (Idempotent Sync Store) ---

    def get_operational_event_by_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM operational_events WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            if not row:
                return None
            return self._deserialize_op_event(dict(row))

    def save_operational_event(
        self,
        event_id: str,
        idempotency_key: str,
        session_id: str,
        subject_id: str,
        role: str,
        device_id: Optional[str],
        asset_id: Optional[str],
        action_type: str,
        device_timestamp: Optional[datetime],
        monotonic_offset_ms: Optional[int],
        reconstructed_duration_ms: Optional[int],
        server_received_at: datetime,
        clock_skew_seconds: Optional[float],
        clock_skew_flagged: bool,
        verification_status: str,
        payload: dict[str, Any],
    ) -> tuple[dict[str, Any], bool]:
        with self._lock:
            existing = self.get_operational_event_by_key(idempotency_key)
            if existing:
                return existing, True

            self._conn.execute(
                """
                INSERT INTO operational_events
                    (event_id, idempotency_key, session_id, subject_id, role, device_id, asset_id,
                     action_type, device_timestamp, monotonic_offset_ms, reconstructed_duration_ms,
                     server_received_at, clock_skew_seconds, clock_skew_flagged, verification_status, payload_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    event_id,
                    idempotency_key,
                    session_id,
                    subject_id,
                    role,
                    device_id,
                    asset_id,
                    action_type,
                    to_iso(device_timestamp),
                    monotonic_offset_ms,
                    reconstructed_duration_ms,
                    to_iso(server_received_at),
                    clock_skew_seconds,
                    1 if clock_skew_flagged else 0,
                    verification_status,
                    json.dumps(payload),
                ),
            )
            self._conn.commit()
            saved = self.get_operational_event_by_key(idempotency_key)
            return saved, False  # type: ignore[return-value]

    @staticmethod
    def _deserialize_op_event(row: dict[str, Any]) -> dict[str, Any]:
        row["clock_skew_flagged"] = bool(row["clock_skew_flagged"])
        row["payload"] = json.loads(row.pop("payload_json", "{}"))
        return row

    # --- Asset Filter / Media Units ---

    def upsert_filter_unit(
        self,
        unit_id: str,
        asset_id: str,
        unit_name: str,
        media_type: str = "Filter Cartridge",
        service_interval_days: int = 90,
        cycles_since_reset: int = 0,
        rated_capacity_m3: float = 1000.0,
        backwash_volume_threshold_m3: float = 120.0,
        bed_volume_m3: float = 0.25,
        nominal_flow_rate_m3h: float = 2.0,
        max_turbidity_ntu: float = 1.0,
        technology_type: str = "Sand_Multimedia",
        head_type: str = "MANUAL",
        auto_head_recommended_schedule: Optional[str] = None,
        auto_head_configured_schedule: Optional[str] = None,
        auto_head_last_checked_at: Optional[datetime] = None,
        auto_head_check_interval_days: int = 14,
        max_delta_p_bar: float = 1.5,
        replacement_part_item_code: str = "PART-FILTER-MEDIA",
        rated_contaminant_load: Optional[float] = None,
        auto_schedule_mode: Optional[str] = None,
        auto_interval_days: Optional[int] = None,
        auto_cycles_per_interval: Optional[int] = None,
        operator_check_cadence: Optional[str] = None,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO asset_filter_units (
                    unit_id, asset_id, unit_name, media_type, service_interval_days, cycles_since_reset,
                    rated_capacity_m3, backwash_volume_threshold_m3, bed_volume_m3,
                    nominal_flow_rate_m3h, max_turbidity_ntu, rul_remaining_m3,
                    technology_type, head_type, auto_head_recommended_schedule,
                    auto_head_configured_schedule, auto_head_last_checked_at,
                    auto_head_check_interval_days, max_delta_p_bar, replacement_part_item_code,
                    rated_contaminant_load, auto_schedule_mode, auto_interval_days,
                    auto_cycles_per_interval, operator_check_cadence
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(unit_id) DO UPDATE SET
                    unit_name = excluded.unit_name,
                    media_type = excluded.media_type,
                    service_interval_days = excluded.service_interval_days,
                    cycles_since_reset = excluded.cycles_since_reset,
                    rated_capacity_m3 = excluded.rated_capacity_m3,
                    backwash_volume_threshold_m3 = excluded.backwash_volume_threshold_m3,
                    bed_volume_m3 = excluded.bed_volume_m3,
                    nominal_flow_rate_m3h = excluded.nominal_flow_rate_m3h,
                    max_turbidity_ntu = excluded.max_turbidity_ntu,
                    technology_type = excluded.technology_type,
                    head_type = excluded.head_type,
                    auto_head_recommended_schedule = excluded.auto_head_recommended_schedule,
                    auto_head_configured_schedule = excluded.auto_head_configured_schedule,
                    auto_head_last_checked_at = COALESCE(excluded.auto_head_last_checked_at, asset_filter_units.auto_head_last_checked_at),
                    auto_head_check_interval_days = excluded.auto_head_check_interval_days,
                    max_delta_p_bar = excluded.max_delta_p_bar,
                    replacement_part_item_code = excluded.replacement_part_item_code,
                    rated_contaminant_load = excluded.rated_contaminant_load,
                    auto_schedule_mode = excluded.auto_schedule_mode,
                    auto_interval_days = excluded.auto_interval_days,
                    auto_cycles_per_interval = excluded.auto_cycles_per_interval,
                    operator_check_cadence = excluded.operator_check_cadence
                """,
                (
                    unit_id,
                    asset_id,
                    unit_name,
                    media_type,
                    service_interval_days,
                    cycles_since_reset,
                    rated_capacity_m3,
                    backwash_volume_threshold_m3,
                    bed_volume_m3,
                    nominal_flow_rate_m3h,
                    max_turbidity_ntu,
                    rated_capacity_m3,
                    technology_type,
                    head_type,
                    auto_head_recommended_schedule,
                    auto_head_configured_schedule,
                    to_iso(auto_head_last_checked_at) if isinstance(auto_head_last_checked_at, datetime) else auto_head_last_checked_at,
                    auto_head_check_interval_days,
                    max_delta_p_bar,
                    replacement_part_item_code,
                    rated_contaminant_load,
                    auto_schedule_mode,
                    auto_interval_days,
                    auto_cycles_per_interval,
                    operator_check_cadence,
                ),
            )
            self._conn.commit()
            return self.get_filter_unit(unit_id)  # type: ignore[return-value]

    def get_filter_unit(self, unit_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_filter_units WHERE unit_id = ?", (unit_id,)
            ).fetchone()
            return self._deserialize_filter_unit(dict(row)) if row else None

    def list_filter_units(self, asset_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM asset_filter_units WHERE asset_id = ? ORDER BY unit_id",
                (asset_id,),
            ).fetchall()
            return [self._deserialize_filter_unit(dict(r)) for r in rows]

    def list_all_filter_units(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM asset_filter_units ORDER BY asset_id, unit_id"
            ).fetchall()
            return [self._deserialize_filter_unit(dict(r)) for r in rows]

    def reset_filter_unit(self, unit_id: str, reset_at: datetime, job_card_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            existing = self.get_filter_unit(unit_id)
            rated = existing["rated_capacity_m3"] if existing else 1000.0
            self._conn.execute(
                """
                UPDATE asset_filter_units
                SET cycles_since_reset = 0,
                    last_reset_at = ?,
                    last_reset_job_card_id = ?,
                    cumulative_volume_m3 = 0.0,
                    volume_since_backwash_m3 = 0.0,
                    flow_loss_pct = 0.0,
                    bed_volumes_treated = 0.0,
                    solids_loading_kg = 0.0,
                    adsorption_loading_kg = 0.0,
                    iron_loading_kg = 0.0,
                    contaminant_removed_kg = 0.0,
                    rul_remaining_m3 = ?,
                    rul_estimated_days = NULL,
                    backwash_required = 0,
                    predictive_risk_score = 0.0,
                    lifecycle_status = 'Healthy',
                    backwash_cycle_count = 0,
                    latest_pri_score = 1.0,
                    recovery_status = 'HEALTHY',
                    consecutive_low_recovery_cycles = 0,
                    latest_delta_p_bar = 0.0
                WHERE unit_id = ?
                """,
                (to_iso(reset_at), job_card_id, rated, unit_id),
            )
            self._conn.commit()
            return self.get_filter_unit(unit_id)

    def update_filter_unit_lifecycle(self, unit_id: str, fields: dict[str, Any]) -> Optional[dict[str, Any]]:
        with self._lock:
            self._conn.execute(
                """
                UPDATE asset_filter_units
                SET cumulative_volume_m3 = ?,
                    volume_since_backwash_m3 = ?,
                    latest_flow_rate_m3h = ?,
                    daily_throughput_m3_day = ?,
                    flow_loss_pct = ?,
                    bed_volumes_treated = ?,
                    solids_loading_kg = ?,
                    adsorption_loading_kg = ?,
                    iron_loading_kg = ?,
                    contaminant_removed_kg = ?,
                    latest_turbidity_ntu = ?,
                    rul_remaining_m3 = ?,
                    rul_estimated_days = ?,
                    backwash_required = ?,
                    predictive_risk_score = ?,
                    lifecycle_status = ?,
                    last_volume_reading_id = ?,
                    last_volume_captured_at = ?
                WHERE unit_id = ?
                """,
                (
                    fields["cumulative_volume_m3"],
                    fields["volume_since_backwash_m3"],
                    fields["latest_flow_rate_m3h"],
                    fields["daily_throughput_m3_day"],
                    fields["flow_loss_pct"],
                    fields["bed_volumes_treated"],
                    fields["solids_loading_kg"],
                    fields["adsorption_loading_kg"],
                    fields["iron_loading_kg"],
                    fields["contaminant_removed_kg"],
                    fields["latest_turbidity_ntu"],
                    fields["rul_remaining_m3"],
                    fields["rul_estimated_days"],
                    1 if fields["backwash_required"] else 0,
                    fields["predictive_risk_score"],
                    fields["lifecycle_status"],
                    fields["last_volume_reading_id"],
                    fields["last_volume_captured_at"],
                    unit_id,
                ),
            )
            self._conn.commit()
            return self.get_filter_unit(unit_id)

    def record_filter_backwash(
        self,
        unit_id: str,
        performed_at: Optional[datetime] = None,
        pri_score: Optional[float] = None,
        recovery_status: str = "HEALTHY",
        consecutive_low_recovery_cycles: int = 0,
        post_flow_m3h: Optional[float] = None,
        post_delta_p_bar: Optional[float] = None,
        post_turbidity_ntu: Optional[float] = None,
        observed_auto_schedule: Optional[str] = None,
        increment_cycle_count: bool = True,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            existing = self.get_filter_unit(unit_id)
            if not existing:
                return None
            nominal_q = max(float(existing.get("nominal_flow_rate_m3h") or 2.0), 0.001)
            new_flow_loss = (
                round(max(0.0, ((nominal_q - post_flow_m3h) / nominal_q) * 100.0), 2)
                if post_flow_m3h is not None
                else 0.0
            )
            new_cycle_count = int(existing.get("backwash_cycle_count") or 0) + (1 if increment_cycle_count else 0)
            performed_iso = to_iso(performed_at) if performed_at else existing.get("last_backwash_at")
            auto_checked_iso = (
                to_iso(performed_at)
                if (performed_at and observed_auto_schedule is not None)
                else existing.get("auto_head_last_checked_at")
            )
            self._conn.execute(
                """
                UPDATE asset_filter_units
                SET volume_since_backwash_m3 = 0.0,
                    backwash_required = 0,
                    flow_loss_pct = ?,
                    latest_flow_rate_m3h = COALESCE(?, latest_flow_rate_m3h),
                    latest_delta_p_bar = COALESCE(?, latest_delta_p_bar),
                    latest_turbidity_ntu = COALESCE(?, latest_turbidity_ntu),
                    backwash_cycle_count = ?,
                    last_backwash_at = COALESCE(?, last_backwash_at),
                    latest_pri_score = COALESCE(?, latest_pri_score),
                    recovery_status = ?,
                    consecutive_low_recovery_cycles = ?,
                    auto_head_configured_schedule = COALESCE(?, auto_head_configured_schedule),
                    auto_head_last_checked_at = COALESCE(?, auto_head_last_checked_at),
                    lifecycle_status = CASE
                        WHEN ? = 'IRREVERSIBLE_EXHAUSTION' THEN 'Critical_Replace'
                        WHEN ? = 'LOW_RECOVERY' AND lifecycle_status IN ('Healthy', 'Backwash_Due') THEN 'Maintenance_Soon'
                        WHEN lifecycle_status = 'Backwash_Due' THEN 'Healthy'
                        ELSE lifecycle_status
                    END
                WHERE unit_id = ?
                """,
                (
                    new_flow_loss,
                    post_flow_m3h,
                    post_delta_p_bar,
                    post_turbidity_ntu,
                    new_cycle_count,
                    performed_iso,
                    pri_score,
                    recovery_status,
                    consecutive_low_recovery_cycles,
                    observed_auto_schedule,
                    auto_checked_iso,
                    recovery_status,
                    recovery_status,
                    unit_id,
                ),
            )
            self._conn.commit()
            return self.get_filter_unit(unit_id)

    def update_filter_unit_pressure_and_head(
        self,
        unit_id: str,
        latest_delta_p_bar: Optional[float] = None,
        auto_head_configured_schedule: Optional[str] = None,
        auto_head_recommended_schedule: Optional[str] = None,
        auto_head_last_checked_at: Optional[datetime] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            self._conn.execute(
                """
                UPDATE asset_filter_units
                SET latest_delta_p_bar = COALESCE(?, latest_delta_p_bar),
                    auto_head_configured_schedule = COALESCE(?, auto_head_configured_schedule),
                    auto_head_recommended_schedule = COALESCE(?, auto_head_recommended_schedule),
                    auto_head_last_checked_at = COALESCE(?, auto_head_last_checked_at)
                WHERE unit_id = ?
                """,
                (
                    latest_delta_p_bar,
                    auto_head_configured_schedule,
                    auto_head_recommended_schedule,
                    to_iso(auto_head_last_checked_at) if isinstance(auto_head_last_checked_at, datetime) else auto_head_last_checked_at,
                    unit_id,
                ),
            )
            self._conn.commit()
            return self.get_filter_unit(unit_id)

    @staticmethod
    def _deserialize_filter_unit(row: dict[str, Any]) -> dict[str, Any]:
        row["backwash_required"] = bool(row.get("backwash_required", 0))
        return row

    # --- Job Cards & ERPNext Handoff Records ---

    def get_job_card_by_id(self, job_card_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_cards WHERE id = ?", (job_card_id,)
            ).fetchone()
            return self._deserialize_job_card(dict(row)) if row else None

    def get_job_card_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_cards WHERE idempotency_key = ?", (idempotency_key,)
            ).fetchone()
            return self._deserialize_job_card(dict(row)) if row else None

    def save_job_card(self, record: dict[str, Any]) -> dict[str, Any]:
        assigned_techs = list(record.get("assigned_technicians") or [])
        primary_tech = record.get("assigned_technician") or (assigned_techs[0] if assigned_techs else "unassigned")
        if primary_tech and primary_tech not in assigned_techs:
            assigned_techs.insert(0, primary_tech)
        asset_id_val = record.get("asset_id")
        if isinstance(asset_id_val, str) and not asset_id_val.strip():
            asset_id_val = None
        channel_scope = record.get("channel_scope") or ("ASSET" if asset_id_val else "JOB_CARD")
        channel_id = record.get("channel_id") or (
            f"asset-{asset_id_val}" if asset_id_val else f"job-{record['job_card_no']}"
        )
        scheduled_val = record.get("scheduled_at")
        if isinstance(scheduled_val, datetime):
            scheduled_val = to_iso(scheduled_val)
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO job_cards (
                    id, job_card_no, asset_id, channel_id, channel_scope,
                    client_name, erpnext_customer_id, site_name,
                    site_location, system_type, job_type, urgency, status,
                    assigned_technician, assigned_technicians_json, scheduled_at,
                    device_id, travel_milestones_json, pre_checklist_json, pre_checklist_recommendation,
                    post_checklist_json, post_checklist_recommendation,
                    timer_sessions_json, before_telemetry_json, after_telemetry_json,
                    work_done_items_json, parts_used_json, billing_config_json, cost_breakdown_json,
                    technician_signoff_json, client_signoff_json, idempotency_key,
                    device_timestamp, monotonic_elapsed_ms, server_received_at,
                    clock_skew_seconds, clock_skew_flagged, verification_status,
                    erpnext_stock_entry_id, erpnext_sales_invoice_id, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    asset_id = excluded.asset_id,
                    channel_id = COALESCE(excluded.channel_id, job_cards.channel_id),
                    channel_scope = excluded.channel_scope,
                    status = excluded.status,
                    assigned_technician = excluded.assigned_technician,
                    assigned_technicians_json = excluded.assigned_technicians_json,
                    scheduled_at = COALESCE(excluded.scheduled_at, job_cards.scheduled_at),
                    travel_milestones_json = excluded.travel_milestones_json,
                    pre_checklist_json = excluded.pre_checklist_json,
                    pre_checklist_recommendation = excluded.pre_checklist_recommendation,
                    post_checklist_json = excluded.post_checklist_json,
                    post_checklist_recommendation = excluded.post_checklist_recommendation,
                    timer_sessions_json = excluded.timer_sessions_json,
                    before_telemetry_json = excluded.before_telemetry_json,
                    after_telemetry_json = excluded.after_telemetry_json,
                    work_done_items_json = excluded.work_done_items_json,
                    parts_used_json = excluded.parts_used_json,
                    billing_config_json = excluded.billing_config_json,
                    cost_breakdown_json = excluded.cost_breakdown_json,
                    technician_signoff_json = excluded.technician_signoff_json,
                    client_signoff_json = excluded.client_signoff_json,
                    clock_skew_seconds = excluded.clock_skew_seconds,
                    clock_skew_flagged = excluded.clock_skew_flagged,
                    verification_status = excluded.verification_status,
                    erpnext_stock_entry_id = COALESCE(excluded.erpnext_stock_entry_id, job_cards.erpnext_stock_entry_id),
                    erpnext_sales_invoice_id = COALESCE(excluded.erpnext_sales_invoice_id, job_cards.erpnext_sales_invoice_id),
                    updated_at = excluded.updated_at
                """,
                (
                    record["id"],
                    record["job_card_no"],
                    asset_id_val,
                    channel_id,
                    channel_scope,
                    record["client_name"],
                    record["erpnext_customer_id"],
                    record.get("site_name", ""),
                    record["site_location"],
                    record.get("system_type", "RO Plant"),
                    record["job_type"],
                    record.get("urgency", "Normal"),
                    record["status"],
                    primary_tech,
                    json.dumps(assigned_techs),
                    scheduled_val,
                    record.get("device_id"),
                    json.dumps(record.get("travel_milestones", [])),
                    json.dumps(record.get("pre_checklist", [])),
                    str(record.get("pre_checklist_recommendation") or ""),
                    json.dumps(record.get("post_checklist", [])),
                    str(record.get("post_checklist_recommendation") or ""),
                    json.dumps(record.get("timer_sessions", [])),
                    json.dumps(record.get("before_telemetry", {})),
                    json.dumps(record.get("after_telemetry", {})),
                    json.dumps(record.get("work_done_items", [])),
                    json.dumps(record.get("parts_used", [])),
                    json.dumps(record.get("billing_config", {})),
                    json.dumps(record.get("cost_breakdown", {})),
                    json.dumps(record["technician_signoff"]) if record.get("technician_signoff") else None,
                    json.dumps(record["client_signoff"]) if record.get("client_signoff") else None,
                    record["idempotency_key"],
                    to_iso(record.get("device_timestamp")) if isinstance(record.get("device_timestamp"), datetime) else record.get("device_timestamp"),
                    record.get("monotonic_elapsed_ms"),
                    to_iso(record["server_received_at"]) if isinstance(record["server_received_at"], datetime) else record["server_received_at"],
                    record.get("clock_skew_seconds"),
                    1 if record.get("clock_skew_flagged") else 0,
                    record.get("verification_status", "Verified"),
                    record.get("erpnext_stock_entry_id"),
                    record.get("erpnext_sales_invoice_id"),
                    to_iso(record["updated_at"]) if isinstance(record["updated_at"], datetime) else record["updated_at"],
                ),
            )
            self._conn.commit()
            return self.get_job_card_by_id(record["id"])  # type: ignore[return-value]

    def list_job_cards(
        self,
        assigned_technician: Optional[str] = None,
        assigned_technician_aliases: Optional[list[str]] = None,
        asset_id: Optional[str] = None,
        status: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        aliases: list[str] = []
        if assigned_technician and assigned_technician.strip():
            aliases.append(assigned_technician.strip())
        if assigned_technician_aliases:
            for alias in assigned_technician_aliases:
                cleaned = str(alias or "").strip()
                if cleaned and cleaned not in aliases:
                    aliases.append(cleaned)
        if aliases:
            alias_clauses: list[str] = []
            for alias in aliases:
                alias_clauses.append("(assigned_technician = ? OR assigned_technicians_json LIKE ?)")
                params.append(alias)
                params.append(f'%"{alias}"%')
            clauses.append(f"({' OR '.join(alias_clauses)})")
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if status:
            clauses.append("status = ?")
            params.append(status)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM job_cards {where} ORDER BY server_received_at DESC",
                params,
            ).fetchall()
            return [self._deserialize_job_card(dict(r)) for r in rows]

    def update_job_card_erpnext_links(
        self,
        job_card_id: str,
        status: str,
        stock_entry_id: Optional[str],
        sales_invoice_id: Optional[str],
        updated_at: datetime,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            self._conn.execute(
                """
                UPDATE job_cards
                SET status = ?,
                    erpnext_stock_entry_id = COALESCE(?, erpnext_stock_entry_id),
                    erpnext_sales_invoice_id = COALESCE(?, erpnext_sales_invoice_id),
                    updated_at = ?
                WHERE id = ?
                """,
                (status, stock_entry_id, sales_invoice_id, to_iso(updated_at), job_card_id),
            )
            self._conn.commit()
            return self.get_job_card_by_id(job_card_id)

    def update_job_card_billing_config(
        self, job_card_id: str, billing_config: dict[str, Any]
    ) -> Optional[dict[str, Any]]:
        now_str = datetime.now(timezone.utc).isoformat()
        with self._lock:
            self._conn.execute(
                """
                UPDATE job_cards
                SET billing_config_json = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                (json.dumps(billing_config), now_str, job_card_id),
            )
            self._conn.commit()
            return self.get_job_card_by_id(job_card_id)

    def save_erpnext_stock_entry(
        self,
        stock_entry_id: str,
        job_card_id: str,
        warehouse: str,
        payload: dict[str, Any],
        synced: bool,
        server_created_at: datetime,
    ) -> dict[str, Any]:
        with self._lock:
            existing = self.get_erpnext_stock_entry_for_job(job_card_id)
            if existing:
                return existing
            self._conn.execute(
                """
                INSERT INTO erpnext_stock_entries
                    (stock_entry_id, job_card_id, stock_entry_type, warehouse, payload_json, synced_to_erpnext, server_created_at)
                VALUES (?, ?, 'Material Issue', ?, ?, ?, ?)
                """,
                (
                    stock_entry_id,
                    job_card_id,
                    warehouse,
                    json.dumps(payload),
                    1 if synced else 0,
                    to_iso(server_created_at),
                ),
            )
            self._conn.commit()
            return self.get_erpnext_stock_entry_for_job(job_card_id)  # type: ignore[return-value]

    def get_erpnext_stock_entry_for_job(self, job_card_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM erpnext_stock_entries WHERE job_card_id = ?", (job_card_id,)
            ).fetchone()
            if not row:
                return None
            res = dict(row)
            res["payload"] = json.loads(res.pop("payload_json"))
            res["synced_to_erpnext"] = bool(res["synced_to_erpnext"])
            return res

    def save_erpnext_sales_invoice(
        self,
        sales_invoice_id: str,
        job_card_id: str,
        customer_id: str,
        grand_total: float,
        payload: dict[str, Any],
        synced: bool,
        server_created_at: datetime,
    ) -> dict[str, Any]:
        with self._lock:
            existing = self.get_erpnext_sales_invoice_for_job(job_card_id)
            if existing:
                return existing
            self._conn.execute(
                """
                INSERT INTO erpnext_sales_invoices
                    (sales_invoice_id, job_card_id, customer_id, docstatus, grand_total, payload_json, synced_to_erpnext, server_created_at)
                VALUES (?, ?, ?, 0, ?, ?, ?, ?)
                """,
                (
                    sales_invoice_id,
                    job_card_id,
                    customer_id,
                    grand_total,
                    json.dumps(payload),
                    1 if synced else 0,
                    to_iso(server_created_at),
                ),
            )
            self._conn.commit()
            return self.get_erpnext_sales_invoice_for_job(job_card_id)  # type: ignore[return-value]

    def get_erpnext_sales_invoice_for_job(self, job_card_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM erpnext_sales_invoices WHERE job_card_id = ?", (job_card_id,)
            ).fetchone()
            if not row:
                return None
            res = dict(row)
            res["payload"] = json.loads(res.pop("payload_json"))
            res["synced_to_erpnext"] = bool(res["synced_to_erpnext"])
            return res

    def list_erpnext_sales_invoices(self, limit: int = 100) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM erpnext_sales_invoices ORDER BY server_created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                res = dict(row)
                res["payload"] = json.loads(res.pop("payload_json"))
                res["synced_to_erpnext"] = bool(res["synced_to_erpnext"])
                out.append(res)
            return out

    def list_erpnext_stock_entries(self, limit: int = 100) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM erpnext_stock_entries ORDER BY server_created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                res = dict(row)
                res["payload"] = json.loads(res.pop("payload_json"))
                res["synced_to_erpnext"] = bool(res["synced_to_erpnext"])
                out.append(res)
            return out

    @staticmethod
    def _deserialize_job_card(row: dict[str, Any]) -> dict[str, Any]:
        row["travel_milestones"] = json.loads(row.pop("travel_milestones_json", "[]") or "[]")
        row["pre_checklist"] = json.loads(row.pop("pre_checklist_json", "[]") or "[]")
        row["pre_checklist_recommendation"] = str(row.get("pre_checklist_recommendation") or "")
        row["post_checklist"] = json.loads(row.pop("post_checklist_json", "[]") or "[]")
        row["post_checklist_recommendation"] = str(row.get("post_checklist_recommendation") or "")
        row["timer_sessions"] = json.loads(row.pop("timer_sessions_json", "[]") or "[]")
        row["before_telemetry"] = json.loads(row.pop("before_telemetry_json", "{}") or "{}")
        row["after_telemetry"] = json.loads(row.pop("after_telemetry_json", "{}") or "{}")
        row["work_done_items"] = json.loads(row.pop("work_done_items_json", "[]") or "[]")
        row["parts_used"] = json.loads(row.pop("parts_used_json", "[]") or "[]")
        row["billing_config"] = json.loads(row.pop("billing_config_json", "{}") or "{}")
        row["cost_breakdown"] = json.loads(row.pop("cost_breakdown_json", "{}") or "{}")
        row["assigned_technicians"] = json.loads(row.pop("assigned_technicians_json", "[]") or "[]")
        if not row["assigned_technicians"] and row.get("assigned_technician"):
            row["assigned_technicians"] = [row["assigned_technician"]]
        tech_sig = row.pop("technician_signoff_json", None)
        client_sig = row.pop("client_signoff_json", None)
        row["technician_signoff"] = json.loads(tech_sig) if tech_sig else None
        row["client_signoff"] = json.loads(client_sig) if client_sig else None
        row["clock_skew_flagged"] = bool(row["clock_skew_flagged"])
        return row

    # --- Camera-Captured Volume Readings & Asset Channel Alerts ---

    def get_volume_reading_by_id(self, reading_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM volume_capture_readings WHERE reading_id = ?", (reading_id,)
            ).fetchone()
            return self._deserialize_volume_reading(dict(row)) if row else None

    def get_volume_reading_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM volume_capture_readings WHERE idempotency_key = ?", (idempotency_key,)
            ).fetchone()
            return self._deserialize_volume_reading(dict(row)) if row else None

    def get_latest_verified_volume_reading(
        self,
        asset_id: str,
        filter_unit_id: Optional[str] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            if filter_unit_id:
                row = self._conn.execute(
                    """
                    SELECT * FROM volume_capture_readings
                    WHERE asset_id = ? AND filter_unit_id = ? AND verification_flag = 'Verified'
                    ORDER BY captured_at_device DESC, server_received_at DESC
                    LIMIT 1
                    """,
                    (asset_id, filter_unit_id),
                ).fetchone()
            else:
                row = self._conn.execute(
                    """
                    SELECT * FROM volume_capture_readings
                    WHERE asset_id = ? AND filter_unit_id IS NULL AND verification_flag = 'Verified'
                    ORDER BY captured_at_device DESC, server_received_at DESC
                    LIMIT 1
                    """,
                    (asset_id,),
                ).fetchone()
            return self._deserialize_volume_reading(dict(row)) if row else None

    def save_volume_capture_reading(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO volume_capture_readings (
                    reading_id, idempotency_key, asset_id, filter_unit_id, meter_type,
                    meter_serial_or_label, photo_uri, photo_remote_url, photo_sha256,
                    ocr_suggested_volume_m3, ocr_confidence, confirmed_volume_m3,
                    captured_at_device, monotonic_elapsed_ms, server_received_at,
                    clock_skew_seconds, clock_skew_flagged, previous_reading_id,
                    previous_volume_m3, delta_volume_m3, elapsed_hours_since_prev,
                    derived_flow_rate_m3h, is_meter_rollover_or_reset, verification_flag,
                    anomaly_flags_json, turbidity_ntu, influent_tss_mg_l, influent_toc_mg_l,
                    influent_iron_mg_l, influent_tds_ppm, effluent_tds_ppm,
                    recorded_by_subject_id, recorded_by_role, device_id
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["reading_id"],
                    record["idempotency_key"],
                    record["asset_id"],
                    record.get("filter_unit_id"),
                    record["meter_type"],
                    record.get("meter_serial_or_label", ""),
                    record["photo_uri"],
                    record.get("photo_remote_url"),
                    record.get("photo_sha256"),
                    record.get("ocr_suggested_volume_m3"),
                    record.get("ocr_confidence"),
                    record["confirmed_volume_m3"],
                    to_iso(record["captured_at_device"])
                    if isinstance(record["captured_at_device"], datetime)
                    else record["captured_at_device"],
                    record["monotonic_elapsed_ms"],
                    to_iso(record["server_received_at"])
                    if isinstance(record["server_received_at"], datetime)
                    else record["server_received_at"],
                    record.get("clock_skew_seconds"),
                    1 if record.get("clock_skew_flagged") else 0,
                    record.get("previous_reading_id"),
                    record.get("previous_volume_m3"),
                    record.get("delta_volume_m3"),
                    record.get("elapsed_hours_since_prev"),
                    record.get("derived_flow_rate_m3h"),
                    1 if record.get("is_meter_rollover_or_reset") else 0,
                    record["verification_flag"],
                    json.dumps(record.get("anomaly_flags", [])),
                    record.get("turbidity_ntu"),
                    record.get("influent_tss_mg_l"),
                    record.get("influent_toc_mg_l"),
                    record.get("influent_iron_mg_l"),
                    record.get("influent_tds_ppm"),
                    record.get("effluent_tds_ppm"),
                    record["recorded_by_subject_id"],
                    record["recorded_by_role"],
                    record.get("device_id"),
                ),
            )
            self._conn.commit()
            return self.get_volume_reading_by_id(record["reading_id"])  # type: ignore[return-value]

    def list_volume_capture_readings(
        self,
        asset_id: Optional[str] = None,
        filter_unit_id: Optional[str] = None,
        verified_only: bool = False,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if filter_unit_id:
            clauses.append("filter_unit_id = ?")
            params.append(filter_unit_id)
        if verified_only:
            clauses.append("verification_flag = 'Verified'")
        params.append(limit)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM volume_capture_readings {where} ORDER BY captured_at_device DESC LIMIT ?",
                params,
            ).fetchall()
            return [self._deserialize_volume_reading(dict(r)) for r in rows]

    @staticmethod
    def _deserialize_volume_reading(row: dict[str, Any]) -> dict[str, Any]:
        row["clock_skew_flagged"] = bool(row.get("clock_skew_flagged", 0))
        row["is_meter_rollover_or_reset"] = bool(row.get("is_meter_rollover_or_reset", 0))
        row["anomaly_flags"] = json.loads(row.pop("anomaly_flags_json", "[]"))
        return row

    def create_asset_channel_alert(
        self,
        alert_id: str,
        asset_id: str,
        filter_unit_id: Optional[str],
        reading_id: Optional[str],
        alert_type: str,
        severity: str,
        title: str,
        message: str,
        metrics: dict[str, Any],
        created_at: datetime,
    ) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO asset_channel_alerts
                    (alert_id, asset_id, filter_unit_id, reading_id, alert_type, severity, title, message, metrics_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    alert_id,
                    asset_id,
                    filter_unit_id,
                    reading_id,
                    alert_type,
                    severity,
                    title,
                    message,
                    json.dumps(metrics),
                    to_iso(created_at),
                ),
            )
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM asset_channel_alerts WHERE alert_id = ?", (alert_id,)
            ).fetchone()
            return self._deserialize_alert(dict(row))

    def list_asset_channel_alerts(self, asset_id: str, limit: int = 50) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM asset_channel_alerts WHERE asset_id = ? ORDER BY created_at DESC LIMIT ?",
                (asset_id, limit),
            ).fetchall()
            return [self._deserialize_alert(dict(r)) for r in rows]

    @staticmethod
    def _deserialize_alert(row: dict[str, Any]) -> dict[str, Any]:
        row["metrics"] = json.loads(row.pop("metrics_json", "{}"))
        return row

    # --- Filter Maintenance Cycles (Backwash / Regeneration / CIP / Auto-Head Check) ---

    def save_filter_maintenance_cycle(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO filter_maintenance_cycles (
                    cycle_id, unit_id, asset_id, cycle_type, head_type,
                    pre_flow_m3h, post_flow_m3h, pre_delta_p_bar, post_delta_p_bar,
                    pre_turbidity_ntu, post_turbidity_ntu, pri_score, recovery_status,
                    observed_auto_schedule, notes, performed_by, performed_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["cycle_id"],
                    record["unit_id"],
                    record["asset_id"],
                    record["cycle_type"],
                    record["head_type"],
                    record.get("pre_flow_m3h"),
                    record.get("post_flow_m3h"),
                    record.get("pre_delta_p_bar"),
                    record.get("post_delta_p_bar"),
                    record.get("pre_turbidity_ntu"),
                    record.get("post_turbidity_ntu"),
                    record.get("pri_score"),
                    record.get("recovery_status", "HEALTHY"),
                    record.get("observed_auto_schedule"),
                    record.get("notes", ""),
                    record["performed_by"],
                    to_iso(record["performed_at"])
                    if isinstance(record["performed_at"], datetime)
                    else record["performed_at"],
                ),
            )
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM filter_maintenance_cycles WHERE cycle_id = ?",
                (record["cycle_id"],),
            ).fetchone()
            return dict(row)

    def list_filter_maintenance_cycles(
        self,
        unit_id: Optional[str] = None,
        asset_id: Optional[str] = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if unit_id:
            clauses.append("unit_id = ?")
            params.append(unit_id)
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(limit)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM filter_maintenance_cycles {where} ORDER BY performed_at DESC LIMIT ?",
                params,
            ).fetchall()
            return [dict(r) for r in rows]

    # --- System Admin Action Prompts (Deduplicated & Escalatable) ---

    def get_active_admin_prompt_by_dedup_key(self, dedup_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                """
                SELECT * FROM admin_action_prompts
                WHERE dedup_key = ? AND status IN ('OPEN', 'ACKNOWLEDGED', 'JOB_CARD_CREATED')
                ORDER BY updated_at DESC
                LIMIT 1
                """,
                (dedup_key,),
            ).fetchone()
            return self._deserialize_admin_prompt(dict(row)) if row else None

    def get_admin_action_prompt(self, prompt_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM admin_action_prompts WHERE prompt_id = ?",
                (prompt_id,),
            ).fetchone()
            return self._deserialize_admin_prompt(dict(row)) if row else None

    def upsert_admin_action_prompt(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO admin_action_prompts (
                    prompt_id, dedup_key, asset_id, filter_unit_id, unit_name,
                    technology_type, head_type, prompt_reason, decision_action,
                    severity, status, title, summary, recommended_next_step,
                    quick_action_type, quick_action_payload_json, evidence_snapshot_json,
                    fingerprint_rul_m3, fingerprint_rul_days, fingerprint_status,
                    fingerprint_reading_id, linked_job_card_id, occurrence_count,
                    created_at, updated_at, last_notified_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(prompt_id) DO UPDATE SET
                    decision_action = excluded.decision_action,
                    severity = excluded.severity,
                    status = excluded.status,
                    title = excluded.title,
                    summary = excluded.summary,
                    recommended_next_step = excluded.recommended_next_step,
                    quick_action_type = excluded.quick_action_type,
                    quick_action_payload_json = excluded.quick_action_payload_json,
                    evidence_snapshot_json = excluded.evidence_snapshot_json,
                    fingerprint_rul_m3 = excluded.fingerprint_rul_m3,
                    fingerprint_rul_days = excluded.fingerprint_rul_days,
                    fingerprint_status = excluded.fingerprint_status,
                    fingerprint_reading_id = excluded.fingerprint_reading_id,
                    linked_job_card_id = COALESCE(excluded.linked_job_card_id, admin_action_prompts.linked_job_card_id),
                    occurrence_count = excluded.occurrence_count,
                    updated_at = excluded.updated_at,
                    last_notified_at = excluded.last_notified_at
                """,
                (
                    record["prompt_id"],
                    record["dedup_key"],
                    record["asset_id"],
                    record["filter_unit_id"],
                    record["unit_name"],
                    record["technology_type"],
                    record["head_type"],
                    record["prompt_reason"],
                    record["decision_action"],
                    record["severity"],
                    record.get("status", "OPEN"),
                    record["title"],
                    record["summary"],
                    record["recommended_next_step"],
                    record["quick_action_type"],
                    json.dumps(record.get("quick_action_payload", {})),
                    json.dumps(record.get("evidence_snapshot", {})),
                    record.get("fingerprint_rul_m3"),
                    record.get("fingerprint_rul_days"),
                    record.get("fingerprint_status", ""),
                    record.get("fingerprint_reading_id"),
                    record.get("linked_job_card_id"),
                    record.get("occurrence_count", 1),
                    to_iso(record["created_at"]) if isinstance(record["created_at"], datetime) else record["created_at"],
                    to_iso(record["updated_at"]) if isinstance(record["updated_at"], datetime) else record["updated_at"],
                    to_iso(record["last_notified_at"]) if isinstance(record["last_notified_at"], datetime) else record["last_notified_at"],
                ),
            )
            self._conn.commit()
            return self.get_admin_action_prompt(record["prompt_id"])  # type: ignore[return-value]

    def list_admin_action_prompts(
        self,
        asset_id: Optional[str] = None,
        filter_unit_id: Optional[str] = None,
        status: Optional[str] = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if filter_unit_id:
            clauses.append("filter_unit_id = ?")
            params.append(filter_unit_id)
        if status:
            clauses.append("status = ?")
            params.append(status)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(limit)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM admin_action_prompts {where} ORDER BY updated_at DESC LIMIT ?",
                params,
            ).fetchall()
            return [self._deserialize_admin_prompt(dict(r)) for r in rows]

    def update_admin_prompt_status(
        self,
        prompt_id: str,
        status: str,
        updated_at: datetime,
        linked_job_card_id: Optional[str] = None,
        follow_up_outcome: Optional[str] = None,
        client_feedback: Optional[str] = None,
        next_reminder_at: Optional[datetime] = None,
        clear_next_reminder: bool = False,
        contact_name: Optional[str] = None,
        contact_phone: Optional[str] = None,
        feedback_entry: Optional[dict[str, Any]] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            existing_row = self._conn.execute(
                "SELECT feedback_history_json, next_reminder_at FROM admin_action_prompts WHERE prompt_id = ?",
                (prompt_id,),
            ).fetchone()
            if not existing_row:
                return None

            history = json.loads(existing_row["feedback_history_json"] or "[]")
            if feedback_entry is not None:
                history.append(feedback_entry)

            resolved_next_reminder: Optional[str]
            if clear_next_reminder:
                resolved_next_reminder = None
            elif next_reminder_at is not None:
                resolved_next_reminder = to_iso(next_reminder_at)
            else:
                resolved_next_reminder = existing_row["next_reminder_at"]

            self._conn.execute(
                """
                UPDATE admin_action_prompts
                SET status = ?,
                    linked_job_card_id = COALESCE(?, linked_job_card_id),
                    follow_up_outcome = COALESCE(?, follow_up_outcome),
                    client_feedback = COALESCE(?, client_feedback),
                    next_reminder_at = ?,
                    contact_name = COALESCE(?, contact_name),
                    contact_phone = COALESCE(?, contact_phone),
                    feedback_history_json = ?,
                    updated_at = ?
                WHERE prompt_id = ?
                """,
                (
                    status,
                    linked_job_card_id,
                    follow_up_outcome,
                    client_feedback,
                    resolved_next_reminder,
                    contact_name,
                    contact_phone,
                    json.dumps(history),
                    to_iso(updated_at),
                    prompt_id,
                ),
            )
            self._conn.commit()
            return self.get_admin_action_prompt(prompt_id)

    @staticmethod
    def _deserialize_admin_prompt(row: dict[str, Any]) -> dict[str, Any]:
        row["quick_action_payload"] = json.loads(row.pop("quick_action_payload_json", "{}"))
        row["evidence_snapshot"] = json.loads(row.pop("evidence_snapshot_json", "{}"))
        row["feedback_history"] = json.loads(row.pop("feedback_history_json", "[]") or "[]")
        row.setdefault("follow_up_outcome", "PENDING_CALL")
        row.setdefault("client_feedback", "")
        row.setdefault("next_reminder_at", None)
        row.setdefault("contact_name", "")
        row.setdefault("contact_phone", "")
        return row

    # ------------------------------------------------------------------
    # Asset & Job Card Chat Layer
    # ------------------------------------------------------------------

    def upsert_chat_channel(self, channel: dict[str, Any]) -> dict[str, Any]:
        now_iso = to_iso(channel["updated_at"]) if isinstance(channel["updated_at"], datetime) else channel["updated_at"]
        created_iso = to_iso(channel["created_at"]) if isinstance(channel["created_at"], datetime) else channel["created_at"]
        last_msg = channel.get("last_message_at")
        if isinstance(last_msg, datetime):
            last_msg = to_iso(last_msg)
        asset_id_val = channel.get("asset_id")
        if isinstance(asset_id_val, str) and not asset_id_val.strip():
            asset_id_val = None
        channel_scope = channel.get("channel_scope") or ("ASSET" if asset_id_val else "JOB_CARD")
        assigned_members = list(channel.get("assigned_members") or [])
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO asset_chat_channels (
                    channel_id, channel_scope, asset_id, job_card_id, job_card_no,
                    channel_name, site_name, system_type, assigned_members_json,
                    last_message_at, unread_alert_count, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(channel_id) DO UPDATE SET
                    channel_scope = excluded.channel_scope,
                    asset_id = COALESCE(excluded.asset_id, asset_chat_channels.asset_id),
                    job_card_id = COALESCE(excluded.job_card_id, asset_chat_channels.job_card_id),
                    job_card_no = COALESCE(excluded.job_card_no, asset_chat_channels.job_card_no),
                    channel_name = CASE WHEN excluded.channel_name <> '' THEN excluded.channel_name ELSE asset_chat_channels.channel_name END,
                    site_name = CASE WHEN excluded.site_name <> '' THEN excluded.site_name ELSE asset_chat_channels.site_name END,
                    system_type = CASE WHEN excluded.system_type <> '' THEN excluded.system_type ELSE asset_chat_channels.system_type END,
                    assigned_members_json = CASE
                        WHEN excluded.assigned_members_json <> '[]' THEN excluded.assigned_members_json
                        ELSE asset_chat_channels.assigned_members_json
                    END,
                    last_message_at = COALESCE(excluded.last_message_at, asset_chat_channels.last_message_at),
                    unread_alert_count = CASE
                        WHEN excluded.unread_alert_count > asset_chat_channels.unread_alert_count
                        THEN excluded.unread_alert_count
                        ELSE asset_chat_channels.unread_alert_count
                    END,
                    updated_at = excluded.updated_at
                """,
                (
                    channel["channel_id"],
                    channel_scope,
                    asset_id_val,
                    channel.get("job_card_id"),
                    channel.get("job_card_no"),
                    channel["channel_name"],
                    channel.get("site_name", ""),
                    channel.get("system_type", "Water System"),
                    json.dumps(assigned_members),
                    last_msg,
                    channel.get("unread_alert_count", 0),
                    created_iso,
                    now_iso,
                ),
            )
            self._conn.commit()
            return self.get_chat_channel(channel["channel_id"])  # type: ignore[return-value]

    @staticmethod
    def _deserialize_chat_channel(row: dict[str, Any]) -> dict[str, Any]:
        row["assigned_members"] = json.loads(row.pop("assigned_members_json", "[]") or "[]")
        row["channel_scope"] = row.get("channel_scope") or ("ASSET" if row.get("asset_id") else "JOB_CARD")
        return row

    def get_chat_channel(self, channel_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_chat_channels WHERE channel_id = ?",
                (channel_id,),
            ).fetchone()
            return self._deserialize_chat_channel(dict(row)) if row else None

    def get_chat_channel_by_asset(self, asset_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_chat_channels WHERE asset_id = ?",
                (asset_id,),
            ).fetchone()
            return self._deserialize_chat_channel(dict(row)) if row else None

    def get_chat_channel_by_job_card(self, job_card_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_chat_channels WHERE job_card_id = ?",
                (job_card_id,),
            ).fetchone()
            return self._deserialize_chat_channel(dict(row)) if row else None

    def list_chat_channels(self, asset_id: Optional[str] = None) -> list[dict[str, Any]]:
        with self._lock:
            if asset_id:
                rows = self._conn.execute(
                    "SELECT * FROM asset_chat_channels WHERE asset_id = ? ORDER BY COALESCE(last_message_at, updated_at) DESC",
                    (asset_id,),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM asset_chat_channels ORDER BY COALESCE(last_message_at, updated_at) DESC",
                ).fetchall()
            return [self._deserialize_chat_channel(dict(r)) for r in rows]

    def list_known_asset_ids(self) -> list[str]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT asset_id FROM asset_chat_channels
                UNION
                SELECT asset_id FROM asset_qr_access
                UNION
                SELECT asset_id FROM job_cards
                UNION
                SELECT asset_id FROM asset_filter_units
                UNION
                SELECT asset_id FROM volume_capture_readings
                UNION
                SELECT asset_id FROM asset_system_builds
                ORDER BY asset_id ASC
                """
            ).fetchall()
            return [str(r["asset_id"]) for r in rows if r["asset_id"]]

    def get_chat_message_by_idempotency(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM chat_messages WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return self._deserialize_chat_message(dict(row)) if row else None

    def get_chat_message(self, message_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM chat_messages WHERE message_id = ?",
                (message_id,),
            ).fetchone()
            return self._deserialize_chat_message(dict(row)) if row else None

    def create_chat_message_idempotent(
        self,
        record: dict[str, Any],
        increment_alert_badge: bool = False,
    ) -> tuple[dict[str, Any], bool]:
        """Inserts a chat message by idempotency_key; returns (message, is_duplicate)."""
        with self._lock:
            existing = self.get_chat_message_by_idempotency(record["idempotency_key"])
            if existing is not None:
                return existing, True

            occurred_iso = (
                to_iso(record["occurred_at_device"])
                if isinstance(record["occurred_at_device"], datetime)
                else record["occurred_at_device"]
            )
            server_iso = (
                to_iso(record["server_received_at"])
                if isinstance(record["server_received_at"], datetime)
                else record["server_received_at"]
            )
            self._conn.execute(
                """
                INSERT INTO chat_messages (
                    message_id, idempotency_key, channel_id, asset_id, job_card_id,
                    parent_message_id, sender_type, sender_id, sender_name, sender_role_badge,
                    message_kind, body_text, attachment_url, attachment_local_uri,
                    structured_payload_json, occurred_at_device, monotonic_elapsed_ms,
                    server_received_at, sync_status
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["message_id"],
                    record["idempotency_key"],
                    record["channel_id"],
                    record["asset_id"],
                    record.get("job_card_id"),
                    record.get("parent_message_id"),
                    record["sender_type"],
                    record["sender_id"],
                    record["sender_name"],
                    record["sender_role_badge"],
                    record["message_kind"],
                    record.get("body_text", ""),
                    record.get("attachment_url"),
                    record.get("attachment_local_uri"),
                    json.dumps(record.get("structured_payload", {})),
                    occurred_iso,
                    int(record.get("monotonic_elapsed_ms", 0)),
                    server_iso,
                    record.get("sync_status", "Synced"),
                ),
            )
            alert_delta = 1 if increment_alert_badge else 0
            self._conn.execute(
                """
                UPDATE asset_chat_channels
                SET last_message_at = ?,
                    unread_alert_count = unread_alert_count + ?,
                    updated_at = ?
                WHERE channel_id = ?
                """,
                (server_iso, alert_delta, server_iso, record["channel_id"]),
            )
            self._conn.commit()
            created = self.get_chat_message(record["message_id"])
            return created, False  # type: ignore[return-value]

    def list_chat_messages(
        self,
        channel_id: str,
        job_card_id: Optional[str] = None,
        parent_message_id: Optional[str] = None,
        before: Optional[str] = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        clauses = ["channel_id = ?"]
        params: list[Any] = [channel_id]
        if job_card_id:
            clauses.append("job_card_id = ?")
            params.append(job_card_id)
        if parent_message_id:
            clauses.append("parent_message_id = ?")
            params.append(parent_message_id)
        if before:
            clauses.append("server_received_at < ?")
            params.append(before)
        params.append(limit)
        with self._lock:
            rows = self._conn.execute(
                f"""
                SELECT * FROM chat_messages
                WHERE {' AND '.join(clauses)}
                ORDER BY occurred_at_device ASC, server_received_at ASC
                LIMIT ?
                """,
                params,
            ).fetchall()
            return [self._deserialize_chat_message(dict(r)) for r in rows]

    @staticmethod
    def _deserialize_chat_message(row: dict[str, Any]) -> dict[str, Any]:
        row["structured_payload"] = json.loads(row.pop("structured_payload_json", "{}"))
        return row

    # --- Job Attachments (Job Image Sharing) ---

    def get_job_attachment_by_idempotency(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_attachments WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return dict(row) if row else None

    def get_job_attachment(self, attachment_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_attachments WHERE attachment_id = ?",
                (attachment_id,),
            ).fetchone()
            return dict(row) if row else None

    def create_job_attachment_idempotent(
        self, record: dict[str, Any]
    ) -> tuple[dict[str, Any], bool]:
        """Inserts a job attachment idempotently by idempotency_key; returns (record, is_duplicate)."""
        with self._lock:
            existing = self.get_job_attachment_by_idempotency(record["idempotency_key"])
            if existing is not None:
                return existing, True
            captured_iso = (
                to_iso(record["captured_at_device"])
                if isinstance(record["captured_at_device"], datetime)
                else record["captured_at_device"]
            )
            server_iso = (
                to_iso(record["server_received_at"])
                if isinstance(record["server_received_at"], datetime)
                else record["server_received_at"]
            )
            self._conn.execute(
                """
                INSERT INTO job_attachments (
                    attachment_id, idempotency_key, asset_id, job_card_id, chat_message_id,
                    uploaded_by_id, uploaded_by_role, photo_tag, caption,
                    local_file_uri, compressed_file_uri, remote_url, thumbnail_url,
                    file_size_bytes, sha256_hash, visibility,
                    captured_at_device, monotonic_elapsed_ms, server_received_at, upload_status
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["attachment_id"],
                    record["idempotency_key"],
                    record["asset_id"],
                    record.get("job_card_id"),
                    record.get("chat_message_id"),
                    record["uploaded_by_id"],
                    record["uploaded_by_role"],
                    record.get("photo_tag", "General"),
                    record.get("caption", ""),
                    record.get("local_file_uri"),
                    record.get("compressed_file_uri"),
                    record["remote_url"],
                    record["thumbnail_url"],
                    int(record.get("file_size_bytes", 0)),
                    record.get("sha256_hash"),
                    record.get("visibility", "Shared_Asset_Thread"),
                    captured_iso,
                    int(record.get("monotonic_elapsed_ms", 0)),
                    server_iso,
                    record.get("upload_status", "Synced"),
                ),
            )
            self._conn.commit()
            return self.get_job_attachment(record["attachment_id"]), False  # type: ignore[return-value]

    def attach_chat_message_to_attachment(self, attachment_id: str, chat_message_id: str) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE job_attachments SET chat_message_id = ? WHERE attachment_id = ?",
                (chat_message_id, attachment_id),
            )
            self._conn.commit()

    def list_job_attachments(
        self,
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        photo_tag: Optional[str] = None,
        include_internal: bool = True,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if job_card_id:
            clauses.append("job_card_id = ?")
            params.append(job_card_id)
        if photo_tag:
            clauses.append("photo_tag = ?")
            params.append(photo_tag)
        if not include_internal:
            clauses.append("visibility = 'Shared_Asset_Thread'")
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM job_attachments {where} ORDER BY captured_at_device ASC, server_received_at ASC",
                params,
            ).fetchall()
            return [dict(r) for r in rows]

    # --- Inventory Part Requests & ERPNext Material Requests ---

    def get_inventory_request_by_idempotency(
        self, idempotency_key: str
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM inventory_part_requests WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return self._hydrate_inventory_request(dict(row)) if row else None

    def get_inventory_request(self, request_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM inventory_part_requests WHERE request_id = ?",
                (request_id,),
            ).fetchone()
            return self._hydrate_inventory_request(dict(row)) if row else None

    def _hydrate_inventory_request(self, row: dict[str, Any]) -> dict[str, Any]:
        row["reference_photo_ids"] = json.loads(row.pop("reference_photo_ids_json", "[]"))
        line_rows = self._conn.execute(
            "SELECT * FROM inventory_request_lines WHERE request_id = ? ORDER BY rowid ASC",
            (row["request_id"],),
        ).fetchall()
        lines: list[dict[str, Any]] = []
        for lr in line_rows:
            ld = dict(lr)
            ld["is_custom_unlisted_item"] = bool(ld["is_custom_unlisted_item"])
            lines.append(ld)
        row["lines"] = lines
        return row

    def create_inventory_request_idempotent(
        self,
        record: dict[str, Any],
        lines: list[dict[str, Any]],
    ) -> tuple[dict[str, Any], bool]:
        with self._lock:
            existing = self.get_inventory_request_by_idempotency(record["idempotency_key"])
            if existing is not None:
                return existing, True
            created_iso = (
                to_iso(record["created_at_device"])
                if isinstance(record["created_at_device"], datetime)
                else record["created_at_device"]
            )
            server_iso = (
                to_iso(record["server_received_at"])
                if isinstance(record["server_received_at"], datetime)
                else record["server_received_at"]
            )
            self._conn.execute(
                """
                INSERT INTO inventory_part_requests (
                    request_id, idempotency_key, job_card_id, asset_id, chat_message_id,
                    requested_by_tech_id, requested_by_name, urgency, fulfillment_mode,
                    notes, reference_photo_ids_json, status,
                    reviewed_by_inventory_manager_id, reviewed_at, review_notes,
                    erpnext_material_request_id, erpnext_stock_entry_id,
                    created_at_device, server_received_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["request_id"],
                    record["idempotency_key"],
                    record["job_card_id"],
                    record["asset_id"],
                    record.get("chat_message_id"),
                    record["requested_by_tech_id"],
                    record["requested_by_name"],
                    record.get("urgency", "Immediate_On_Site"),
                    record.get("fulfillment_mode", "Tech_Pickup"),
                    record.get("notes", ""),
                    json.dumps(record.get("reference_photo_ids", [])),
                    record.get("status", "Pending_Inventory_Approval"),
                    record.get("reviewed_by_inventory_manager_id"),
                    record.get("reviewed_at"),
                    record.get("review_notes", ""),
                    record.get("erpnext_material_request_id"),
                    record.get("erpnext_stock_entry_id"),
                    created_iso,
                    server_iso,
                    server_iso,
                ),
            )
            for line in lines:
                self._conn.execute(
                    """
                    INSERT INTO inventory_request_lines (
                        line_id, request_id, erpnext_item_code, item_name,
                        requested_qty, approved_qty, uom, warehouse, unit_rate_hint,
                        is_custom_unlisted_item, coverage_hint, substituted_item_code, substitution_note
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        line["line_id"],
                        record["request_id"],
                        line.get("erpnext_item_code"),
                        line["item_name"],
                        float(line["requested_qty"]),
                        line.get("approved_qty"),
                        line.get("uom", "Nos"),
                        line.get("warehouse"),
                        float(line.get("unit_rate_hint", 0.0)),
                        1 if line.get("is_custom_unlisted_item", False) else 0,
                        line.get("coverage_hint", "Billable"),
                        line.get("substituted_item_code"),
                        line.get("substitution_note", ""),
                    ),
                )
            self._conn.commit()
            return self.get_inventory_request(record["request_id"]), False  # type: ignore[return-value]

    def attach_chat_message_to_inventory_request(
        self, request_id: str, chat_message_id: str
    ) -> None:
        with self._lock:
            self._conn.execute(
                "UPDATE inventory_part_requests SET chat_message_id = ? WHERE request_id = ?",
                (chat_message_id, request_id),
            )
            self._conn.commit()

    def list_inventory_requests(
        self,
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        status: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if job_card_id:
            clauses.append("job_card_id = ?")
            params.append(job_card_id)
        if status:
            clauses.append("status = ?")
            params.append(status)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM inventory_part_requests {where} ORDER BY server_received_at DESC",
                params,
            ).fetchall()
            return [self._hydrate_inventory_request(dict(r)) for r in rows]

    def update_inventory_request_decision(
        self,
        request_id: str,
        status: str,
        reviewed_by: str,
        reviewed_at: datetime,
        review_notes: str,
        line_updates: list[dict[str, Any]],
        erpnext_material_request_id: Optional[str] = None,
        erpnext_stock_entry_id: Optional[str] = None,
    ) -> Optional[dict[str, Any]]:
        reviewed_iso = to_iso(reviewed_at)
        with self._lock:
            for lu in line_updates:
                self._conn.execute(
                    """
                    UPDATE inventory_request_lines
                    SET approved_qty = COALESCE(?, approved_qty),
                        warehouse = COALESCE(?, warehouse),
                        substituted_item_code = COALESCE(?, substituted_item_code),
                        substitution_note = COALESCE(?, substitution_note)
                    WHERE line_id = ? AND request_id = ?
                    """,
                    (
                        lu.get("approved_qty"),
                        lu.get("warehouse"),
                        lu.get("substituted_item_code"),
                        lu.get("substitution_note"),
                        lu["line_id"],
                        request_id,
                    ),
                )
            self._conn.execute(
                """
                UPDATE inventory_part_requests
                SET status = ?,
                    reviewed_by_inventory_manager_id = ?,
                    reviewed_at = ?,
                    review_notes = ?,
                    erpnext_material_request_id = COALESCE(?, erpnext_material_request_id),
                    erpnext_stock_entry_id = COALESCE(?, erpnext_stock_entry_id),
                    updated_at = ?
                WHERE request_id = ?
                """,
                (
                    status,
                    reviewed_by,
                    reviewed_iso,
                    review_notes,
                    erpnext_material_request_id,
                    erpnext_stock_entry_id,
                    reviewed_iso,
                    request_id,
                ),
            )
            self._conn.commit()
            return self.get_inventory_request(request_id)

    def get_erpnext_material_request_for_request(
        self, request_id: str
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM erpnext_material_requests WHERE request_id = ?",
                (request_id,),
            ).fetchone()
            if not row:
                return None
            res = dict(row)
            res["payload"] = json.loads(res.pop("payload_json", "{}"))
            return res

    def create_erpnext_material_request_idempotent(
        self, record: dict[str, Any]
    ) -> tuple[dict[str, Any], bool]:
        with self._lock:
            existing = self.get_erpnext_material_request_for_request(record["request_id"])
            if existing is not None:
                return existing, True
            created_iso = (
                to_iso(record["server_created_at"])
                if isinstance(record["server_created_at"], datetime)
                else record["server_created_at"]
            )
            self._conn.execute(
                """
                INSERT INTO erpnext_material_requests (
                    material_request_id, request_id, job_card_id, asset_id,
                    material_request_type, set_warehouse, docstatus, payload_json, server_created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["material_request_id"],
                    record["request_id"],
                    record["job_card_id"],
                    record["asset_id"],
                    record["material_request_type"],
                    record.get("set_warehouse", "Main Depot - PURV"),
                    int(record.get("docstatus", 1)),
                    json.dumps(record.get("payload", {})),
                    created_iso,
                ),
            )
            self._conn.commit()
            return self.get_erpnext_material_request_for_request(record["request_id"]), False  # type: ignore[return-value]

    def create_inventory_manager_notification(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            created_iso = (
                to_iso(record["created_at"])
                if isinstance(record["created_at"], datetime)
                else record["created_at"]
            )
            self._conn.execute(
                """
                INSERT INTO inventory_manager_notifications (
                    notification_id, request_id, asset_id, job_card_id,
                    recipient_role, title, summary, status, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["notification_id"],
                    record["request_id"],
                    record["asset_id"],
                    record["job_card_id"],
                    record.get("recipient_role", "Inventory_Manager"),
                    record["title"],
                    record["summary"],
                    record.get("status", "UNREAD"),
                    created_iso,
                ),
            )
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM inventory_manager_notifications WHERE notification_id = ?",
                (record["notification_id"],),
            ).fetchone()
            return dict(row)  # type: ignore[arg-type]

    def list_inventory_manager_notifications(
        self, status: Optional[str] = None
    ) -> list[dict[str, Any]]:
        with self._lock:
            if status:
                rows = self._conn.execute(
                    "SELECT * FROM inventory_manager_notifications WHERE status = ? ORDER BY created_at DESC",
                    (status,),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM inventory_manager_notifications ORDER BY created_at DESC"
                ).fetchall()
            return [dict(r) for r in rows]

    # --- Value-Based Asset System Builder ---

    def _deserialize_asset_build(self, row: dict[str, Any]) -> dict[str, Any]:
        build = dict(row)
        build["assembly_cost_lines"] = json.loads(build.pop("assembly_cost_lines_json", "[]") or "[]")
        build["data_sheet"] = json.loads(build.pop("data_sheet_json", "{}") or "{}")
        build["allowed_contacts"] = json.loads(build.pop("allowed_contacts_json", "[]") or "[]")
        build["components"] = self.list_asset_build_components(build["build_id"])
        build["operator_checklist"] = self.list_asset_operator_checklist_by_build(build["build_id"])
        return build

    def save_asset_system_build(
        self,
        build: dict[str, Any],
        components: list[dict[str, Any]],
        checklist_items: list[dict[str, Any]],
    ) -> dict[str, Any]:
        with self._lock:
            created_iso = to_iso(build["created_at"]) if isinstance(build["created_at"], datetime) else build["created_at"]
            updated_iso = to_iso(build["updated_at"]) if isinstance(build["updated_at"], datetime) else build["updated_at"]
            commissioned_iso = (
                to_iso(build.get("commissioned_at"))
                if isinstance(build.get("commissioned_at"), datetime)
                else build.get("commissioned_at")
            )
            self._conn.execute(
                """
                INSERT INTO asset_system_builds (
                    build_id, build_code, asset_id, asset_name, system_type,
                    client_name, erpnext_customer_id, site_name, site_location,
                    site_lat, site_lng, geofence_radius_m,
                    baseline_meter_reading_m3, baseline_meter_photo_uri, site_image_url, currency,
                    components_total_value, assembly_and_commissioning_cost, total_asset_build_value,
                    assembly_cost_lines_json, data_sheet_json, allowed_contacts_json,
                    status, erpnext_bom_id, erpnext_stock_entry_id, erpnext_asset_id,
                    qr_token_id, chat_channel_id, commissioned_by, commissioned_at,
                    created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(build_id) DO UPDATE SET
                    build_code = excluded.build_code,
                    asset_id = excluded.asset_id,
                    asset_name = excluded.asset_name,
                    system_type = excluded.system_type,
                    client_name = excluded.client_name,
                    erpnext_customer_id = excluded.erpnext_customer_id,
                    site_name = excluded.site_name,
                    site_location = excluded.site_location,
                    site_lat = excluded.site_lat,
                    site_lng = excluded.site_lng,
                    geofence_radius_m = excluded.geofence_radius_m,
                    baseline_meter_reading_m3 = excluded.baseline_meter_reading_m3,
                    baseline_meter_photo_uri = excluded.baseline_meter_photo_uri,
                    site_image_url = COALESCE(excluded.site_image_url, asset_system_builds.site_image_url),
                    currency = excluded.currency,
                    components_total_value = excluded.components_total_value,
                    assembly_and_commissioning_cost = excluded.assembly_and_commissioning_cost,
                    total_asset_build_value = excluded.total_asset_build_value,
                    assembly_cost_lines_json = excluded.assembly_cost_lines_json,
                    data_sheet_json = excluded.data_sheet_json,
                    allowed_contacts_json = excluded.allowed_contacts_json,
                    status = excluded.status,
                    erpnext_bom_id = COALESCE(excluded.erpnext_bom_id, asset_system_builds.erpnext_bom_id),
                    erpnext_stock_entry_id = COALESCE(excluded.erpnext_stock_entry_id, asset_system_builds.erpnext_stock_entry_id),
                    erpnext_asset_id = COALESCE(excluded.erpnext_asset_id, asset_system_builds.erpnext_asset_id),
                    qr_token_id = COALESCE(excluded.qr_token_id, asset_system_builds.qr_token_id),
                    chat_channel_id = COALESCE(excluded.chat_channel_id, asset_system_builds.chat_channel_id),
                    commissioned_by = COALESCE(excluded.commissioned_by, asset_system_builds.commissioned_by),
                    commissioned_at = COALESCE(excluded.commissioned_at, asset_system_builds.commissioned_at),
                    updated_at = excluded.updated_at
                """,
                (
                    build["build_id"],
                    build["build_code"],
                    build["asset_id"],
                    build["asset_name"],
                    build["system_type"],
                    build["client_name"],
                    build["erpnext_customer_id"],
                    build["site_name"],
                    build.get("site_location", ""),
                    float(build["site_lat"]),
                    float(build["site_lng"]),
                    float(build.get("geofence_radius_m", 200.0)),
                    float(build.get("baseline_meter_reading_m3", 0.0)),
                    build.get("baseline_meter_photo_uri"),
                    (build.get("site_image_url") or "").strip() or None,
                    build.get("currency", "KES"),
                    float(build["components_total_value"]),
                    float(build["assembly_and_commissioning_cost"]),
                    float(build["total_asset_build_value"]),
                    json.dumps(build.get("assembly_cost_lines", [])),
                    json.dumps(build.get("data_sheet", {})),
                    json.dumps(build.get("allowed_contacts", [])),
                    build.get("status", "Draft"),
                    build.get("erpnext_bom_id"),
                    build.get("erpnext_stock_entry_id"),
                    build.get("erpnext_asset_id"),
                    build.get("qr_token_id"),
                    build.get("chat_channel_id"),
                    build.get("commissioned_by"),
                    commissioned_iso,
                    created_iso,
                    updated_iso,
                ),
            )
            self._conn.execute(
                "DELETE FROM asset_build_component_items WHERE build_id = ?",
                (build["build_id"],),
            )
            for idx, comp in enumerate(components):
                self._conn.execute(
                    """
                    INSERT INTO asset_build_component_items (
                        line_id, build_id, sort_order, erpnext_item_code, item_name,
                        qty, uom, valuation_rate, line_value, is_filter_consumable,
                        technology_type, rated_volume_capacity_m3, rated_contaminant_load,
                        head_type, auto_schedule_mode, auto_interval_days,
                        auto_cycles_per_interval, operator_check_cadence,
                        backwash_volume_threshold_m3, spawned_filter_unit_id
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        comp["line_id"],
                        build["build_id"],
                        idx,
                        comp["erpnext_item_code"],
                        comp["item_name"],
                        float(comp["qty"]),
                        comp.get("uom", "Nos"),
                        float(comp["valuation_rate"]),
                        float(comp["line_value"]),
                        1 if comp.get("is_filter_consumable") else 0,
                        comp.get("technology_type"),
                        comp.get("rated_volume_capacity_m3"),
                        comp.get("rated_contaminant_load"),
                        comp.get("head_type"),
                        comp.get("auto_schedule_mode"),
                        comp.get("auto_interval_days"),
                        comp.get("auto_cycles_per_interval"),
                        comp.get("operator_check_cadence"),
                        comp.get("backwash_volume_threshold_m3"),
                        comp.get("spawned_filter_unit_id"),
                    ),
                )

            self._conn.execute(
                "DELETE FROM asset_operator_checklist_items WHERE build_id = ?",
                (build["build_id"],),
            )
            for idx, item in enumerate(checklist_items):
                self._conn.execute(
                    """
                    INSERT INTO asset_operator_checklist_items (
                        item_id, build_id, asset_id, sort_order, check_type,
                        title, instructions, required, chemical_name,
                        tank_capacity_liters, low_level_alert_pct, cadence,
                        target_min, target_max, unit_label
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        item["item_id"],
                        build["build_id"],
                        build["asset_id"],
                        idx,
                        item["check_type"],
                        item["title"],
                        item.get("instructions", ""),
                        1 if item.get("required", True) else 0,
                        item.get("chemical_name"),
                        item.get("tank_capacity_liters"),
                        item.get("low_level_alert_pct"),
                        item.get("cadence", "DAILY"),
                        item.get("target_min"),
                        item.get("target_max"),
                        item.get("unit_label"),
                    ),
                )
            self._conn.commit()
            return self.get_asset_system_build(build["build_id"])  # type: ignore[return-value]

    def get_asset_system_build(self, build_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_system_builds WHERE build_id = ?",
                (build_id,),
            ).fetchone()
            return self._deserialize_asset_build(dict(row)) if row else None

    def get_asset_system_build_by_asset_id(self, asset_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_system_builds WHERE asset_id = ?",
                (asset_id,),
            ).fetchone()
            return self._deserialize_asset_build(dict(row)) if row else None

    def list_asset_system_builds(self, status: Optional[str] = None) -> list[dict[str, Any]]:
        with self._lock:
            if status:
                rows = self._conn.execute(
                    "SELECT * FROM asset_system_builds WHERE status = ? ORDER BY updated_at DESC",
                    (status,),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM asset_system_builds ORDER BY updated_at DESC"
                ).fetchall()
            return [self._deserialize_asset_build(dict(r)) for r in rows]

    def update_site_image(
        self,
        site_image_url: Optional[str],
        *,
        asset_id: Optional[str] = None,
        build_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        site_name: Optional[str] = None,
        updated_at: Optional[datetime] = None,
    ) -> dict[str, Any]:
        """Updates the default site/project image across linked asset_system_builds and job_cards."""
        with self._lock:
            normalized_url = (site_image_url or "").strip() or None
            resolved_asset_id = (asset_id or "").strip() or None
            resolved_build_id = (build_id or "").strip() or None
            resolved_job_card_id = (job_card_id or "").strip() or None
            resolved_site_name = (site_name or "").strip() or None
            updated_iso = to_iso(updated_at or datetime.now(timezone.utc))

            if resolved_build_id:
                b_row = self._conn.execute(
                    "SELECT build_id, asset_id, site_name FROM asset_system_builds WHERE build_id = ?",
                    (resolved_build_id,),
                ).fetchone()
                if b_row:
                    resolved_asset_id = resolved_asset_id or (str(b_row["asset_id"]).strip() or None)
                    resolved_site_name = resolved_site_name or (str(b_row["site_name"]).strip() or None)

            if resolved_job_card_id:
                jc_row = self._conn.execute(
                    "SELECT id, asset_id, site_name FROM job_cards WHERE id = ?",
                    (resolved_job_card_id,),
                ).fetchone()
                if jc_row:
                    if not resolved_asset_id and jc_row["asset_id"]:
                        resolved_asset_id = str(jc_row["asset_id"]).strip() or None
                    if not resolved_site_name and jc_row["site_name"]:
                        resolved_site_name = str(jc_row["site_name"]).strip() or None

            if resolved_asset_id and not resolved_build_id:
                b_row = self._conn.execute(
                    "SELECT build_id, site_name FROM asset_system_builds WHERE asset_id = ?",
                    (resolved_asset_id,),
                ).fetchone()
                if b_row:
                    resolved_build_id = str(b_row["build_id"]).strip() or None
                    resolved_site_name = resolved_site_name or (str(b_row["site_name"]).strip() or None)

            updated_builds = 0
            if resolved_build_id:
                cur = self._conn.execute(
                    "UPDATE asset_system_builds SET site_image_url = ?, updated_at = ? WHERE build_id = ?",
                    (normalized_url, updated_iso, resolved_build_id),
                )
                updated_builds += cur.rowcount
            elif resolved_asset_id:
                cur = self._conn.execute(
                    "UPDATE asset_system_builds SET site_image_url = ?, updated_at = ? WHERE asset_id = ?",
                    (normalized_url, updated_iso, resolved_asset_id),
                )
                updated_builds += cur.rowcount
            elif resolved_site_name:
                cur = self._conn.execute(
                    "UPDATE asset_system_builds SET site_image_url = ?, updated_at = ? WHERE LOWER(TRIM(site_name)) = LOWER(TRIM(?))",
                    (normalized_url, updated_iso, resolved_site_name),
                )
                updated_builds += cur.rowcount

            updated_job_cards = 0
            jc_clauses: list[str] = []
            jc_params: list[Any] = [normalized_url, updated_iso]
            if resolved_job_card_id:
                jc_clauses.append("id = ?")
                jc_params.append(resolved_job_card_id)
            if resolved_asset_id:
                jc_clauses.append("asset_id = ?")
                jc_params.append(resolved_asset_id)
            if resolved_site_name and not resolved_asset_id:
                jc_clauses.append("LOWER(TRIM(site_name)) = LOWER(TRIM(?))")
                jc_params.append(resolved_site_name)

            if jc_clauses:
                cur = self._conn.execute(
                    f"UPDATE job_cards SET site_image_url = ?, updated_at = ? WHERE {' OR '.join(jc_clauses)}",
                    tuple(jc_params),
                )
                updated_job_cards += cur.rowcount

            self._conn.commit()
            return {
                "site_image_url": normalized_url,
                "asset_id": resolved_asset_id,
                "build_id": resolved_build_id,
                "job_card_id": resolved_job_card_id,
                "site_name": resolved_site_name,
                "updated_builds": updated_builds,
                "updated_job_cards": updated_job_cards,
                "updated_at": updated_iso,
            }

    def list_asset_build_components(self, build_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM asset_build_component_items WHERE build_id = ? ORDER BY sort_order ASC",
                (build_id,),
            ).fetchall()
            out = []
            for r in rows:
                d = dict(r)
                d["is_filter_consumable"] = bool(d["is_filter_consumable"])
                out.append(d)
            return out

    def list_asset_operator_checklist_by_build(self, build_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM asset_operator_checklist_items WHERE build_id = ? ORDER BY sort_order ASC",
                (build_id,),
            ).fetchall()
            out = []
            for r in rows:
                d = dict(r)
                d["required"] = bool(d["required"])
                out.append(d)
            return out

    def list_asset_operator_checklist_by_asset(self, asset_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM asset_operator_checklist_items WHERE asset_id = ? ORDER BY sort_order ASC",
                (asset_id,),
            ).fetchall()
            out = []
            for r in rows:
                d = dict(r)
                d["required"] = bool(d["required"])
                out.append(d)
            return out

    def save_asset_build_template(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            created_iso = to_iso(record["created_at"]) if isinstance(record["created_at"], datetime) else record["created_at"]
            updated_iso = to_iso(record["updated_at"]) if isinstance(record["updated_at"], datetime) else record["updated_at"]
            self._conn.execute(
                """
                INSERT INTO asset_build_templates (
                    template_id, template_name, system_type, description,
                    template_payload_json, created_by, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(template_name) DO UPDATE SET
                    system_type = excluded.system_type,
                    description = excluded.description,
                    template_payload_json = excluded.template_payload_json,
                    updated_at = excluded.updated_at
                """,
                (
                    record["template_id"],
                    record["template_name"],
                    record["system_type"],
                    record.get("description", ""),
                    json.dumps(record.get("template_payload", {})),
                    record.get("created_by", "admin"),
                    created_iso,
                    updated_iso,
                ),
            )
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM asset_build_templates WHERE template_name = ?",
                (record["template_name"],),
            ).fetchone()
            d = dict(row)  # type: ignore[arg-type]
            d["template_payload"] = json.loads(d.pop("template_payload_json", "{}") or "{}")
            return d

    def list_asset_build_templates(self, system_type: Optional[str] = None) -> list[dict[str, Any]]:
        with self._lock:
            if system_type:
                rows = self._conn.execute(
                    "SELECT * FROM asset_build_templates WHERE system_type = ? ORDER BY updated_at DESC",
                    (system_type,),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM asset_build_templates ORDER BY updated_at DESC"
                ).fetchall()
            out = []
            for r in rows:
                d = dict(r)
                d["template_payload"] = json.loads(d.pop("template_payload_json", "{}") or "{}")
                out.append(d)
            return out

    def save_operator_checklist_submission_idempotent(self, record: dict[str, Any]) -> tuple[dict[str, Any], bool]:
        with self._lock:
            existing = self._conn.execute(
                "SELECT * FROM operator_checklist_submissions WHERE idempotency_key = ?",
                (record["idempotency_key"],),
            ).fetchone()
            if existing:
                d = dict(existing)
                d["responses"] = json.loads(d.pop("responses_json", "[]") or "[]")
                d["low_chemical_alerts"] = json.loads(d.pop("low_chemical_alerts_json", "[]") or "[]")
                return d, True
            dev_iso = to_iso(record["device_timestamp"]) if isinstance(record["device_timestamp"], datetime) else record["device_timestamp"]
            srv_iso = to_iso(record["server_received_at"]) if isinstance(record["server_received_at"], datetime) else record["server_received_at"]
            self._conn.execute(
                """
                INSERT INTO operator_checklist_submissions (
                    submission_id, idempotency_key, asset_id, submitted_by_id,
                    submitted_by_role, responses_json, low_chemical_alerts_json,
                    device_timestamp, server_received_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["submission_id"],
                    record["idempotency_key"],
                    record["asset_id"],
                    record["submitted_by_id"],
                    record["submitted_by_role"],
                    json.dumps(record.get("responses", [])),
                    json.dumps(record.get("low_chemical_alerts", [])),
                    dev_iso,
                    srv_iso,
                ),
            )
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM operator_checklist_submissions WHERE submission_id = ?",
                (record["submission_id"],),
            ).fetchone()
            d = dict(row)  # type: ignore[arg-type]
            d["responses"] = json.loads(d.pop("responses_json", "[]") or "[]")
            d["low_chemical_alerts"] = json.loads(d.pop("low_chemical_alerts_json", "[]") or "[]")
            return d, False

    # ------------------------------------------------------------------
    # Realtime Sync Events (WebSocket / SSE Fanout + Reconnect Pull Log)
    # ------------------------------------------------------------------

    def append_realtime_event(
        self,
        *,
        event_id: str,
        event_type: str,
        payload: dict[str, Any],
        created_at: datetime,
        job_card_id: Optional[str] = None,
        asset_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        target_technicians: Optional[list[str]] = None,
    ) -> dict[str, Any]:
        with self._lock:
            cur = self._conn.execute(
                """
                INSERT INTO realtime_events (
                    event_id, event_type, job_card_id, asset_id, channel_id,
                    target_technicians_json, payload_json, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    event_id,
                    event_type,
                    job_card_id,
                    asset_id,
                    channel_id,
                    json.dumps(list(target_technicians or [])),
                    json.dumps(payload),
                    to_iso(created_at),
                ),
            )
            seq = cur.lastrowid
            self._conn.commit()
            row = self._conn.execute(
                "SELECT * FROM realtime_events WHERE event_seq = ?",
                (seq,),
            ).fetchone()
            return self._deserialize_realtime_event(dict(row))  # type: ignore[arg-type]

    def list_realtime_events_with_cursor(
        self,
        *,
        since_seq: int = 0,
        technician_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        limit: int = 200,
    ) -> tuple[list[dict[str, Any]], int]:
        """Returns `(matching_events, latest_scanned_seq)`.

        Scans in batches when `technician_id` is provided so events targeting other technicians
        never starve pagination or stall the client's `since_seq` cursor.
        """
        safe_limit = max(1, int(limit))
        extra_clauses: list[str] = []
        extra_params: list[Any] = []
        if job_card_id:
            extra_clauses.append("job_card_id = ?")
            extra_params.append(job_card_id)
        if channel_id:
            extra_clauses.append("channel_id = ?")
            extra_params.append(channel_id)
        where = " AND ".join(["event_seq > ?", *extra_clauses])

        if not technician_id:
            with self._lock:
                rows = self._conn.execute(
                    f"SELECT * FROM realtime_events WHERE {where} ORDER BY event_seq ASC LIMIT ?",
                    (int(since_seq), *extra_params, safe_limit),
                ).fetchall()
                events = [self._deserialize_realtime_event(dict(r)) for r in rows]
            latest_seq = int(events[-1]["event_seq"]) if events else int(since_seq)
            return events, latest_seq

        matched: list[dict[str, Any]] = []
        cursor = int(since_seq)
        batch_size = max(safe_limit, 200)
        with self._lock:
            while len(matched) < safe_limit:
                rows = self._conn.execute(
                    f"SELECT * FROM realtime_events WHERE {where} ORDER BY event_seq ASC LIMIT ?",
                    (cursor, *extra_params, batch_size),
                ).fetchall()
                if not rows:
                    break
                for r in rows:
                    ev = self._deserialize_realtime_event(dict(r))
                    cursor = max(cursor, int(ev["event_seq"]))
                    targets = ev.get("target_technicians") or []
                    if not targets or technician_id in targets:
                        matched.append(ev)
                        if len(matched) >= safe_limit:
                            break
                if len(rows) < batch_size:
                    break
        return matched, cursor

    def list_realtime_events(
        self,
        *,
        since_seq: int = 0,
        technician_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        channel_id: Optional[str] = None,
        limit: int = 200,
    ) -> list[dict[str, Any]]:
        events, _ = self.list_realtime_events_with_cursor(
            since_seq=since_seq,
            technician_id=technician_id,
            job_card_id=job_card_id,
            channel_id=channel_id,
            limit=limit,
        )
        return events

    @staticmethod
    def _deserialize_realtime_event(row: dict[str, Any]) -> dict[str, Any]:
        row["target_technicians"] = json.loads(row.pop("target_technicians_json", "[]") or "[]")
        row["payload"] = json.loads(row.pop("payload_json", "{}") or "{}")
        return row

    # --- Docker Volume Stored Photos & Technical Data Sheets ---

    def save_stored_photo(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT OR REPLACE INTO stored_photos (
                    photo_id, asset_id, category, filename, content_type,
                    file_size_bytes, sha256_hash, storage_rel_path,
                    uploaded_by_id, uploaded_by_role, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["photo_id"],
                    record["asset_id"],
                    record.get("category", "general"),
                    record["filename"],
                    record["content_type"],
                    int(record.get("file_size_bytes", 0)),
                    record["sha256_hash"],
                    record["storage_rel_path"],
                    record["uploaded_by_id"],
                    record["uploaded_by_role"],
                    to_iso(record["created_at"]),
                ),
            )
            self._conn.commit()
        return self.get_stored_photo(record["photo_id"]) or record

    def get_stored_photo(self, photo_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM stored_photos WHERE photo_id = ?",
                (photo_id,),
            ).fetchone()
            return dict(row) if row else None

    def list_stored_photos(
        self,
        *,
        asset_id: Optional[str] = None,
        category: Optional[str] = None,
        limit: int = 200,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if category:
            clauses.append("category = ?")
            params.append(category)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM stored_photos {where} ORDER BY created_at DESC LIMIT ?",
                (*params, limit),
            ).fetchall()
            return [dict(r) for r in rows]

    def save_asset_datasheet(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT OR REPLACE INTO asset_data_sheets (
                    datasheet_id, asset_id, title, filename, content_type,
                    file_size_bytes, sha256_hash, storage_rel_path,
                    uploaded_by_id, uploaded_by_role, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["datasheet_id"],
                    record["asset_id"],
                    record["title"],
                    record["filename"],
                    record["content_type"],
                    int(record.get("file_size_bytes", 0)),
                    record["sha256_hash"],
                    record["storage_rel_path"],
                    record["uploaded_by_id"],
                    record["uploaded_by_role"],
                    to_iso(record["created_at"]),
                ),
            )
            self._conn.commit()
        return self.get_asset_datasheet(record["datasheet_id"]) or record

    def get_asset_datasheet(self, datasheet_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_data_sheets WHERE datasheet_id = ?",
                (datasheet_id,),
            ).fetchone()
            return dict(row) if row else None

    def list_asset_datasheets(
        self,
        *,
        asset_id: Optional[str] = None,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        with self._lock:
            if asset_id:
                rows = self._conn.execute(
                    "SELECT * FROM asset_data_sheets WHERE asset_id = ? ORDER BY created_at DESC LIMIT ?",
                    (asset_id, limit),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM asset_data_sheets ORDER BY created_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [dict(r) for r in rows]

    def update_asset_build_spec_sheet_url(self, asset_id: str, spec_sheet_url: str) -> bool:
        """Updates data_sheet_json.spec_sheet_url for an asset build if one exists."""
        with self._lock:
            row = self._conn.execute(
                "SELECT build_id, data_sheet_json FROM asset_system_builds WHERE asset_id = ? ORDER BY updated_at DESC LIMIT 1",
                (asset_id,),
            ).fetchone()
            if not row:
                return False
            data_sheet = json.loads(row["data_sheet_json"] or "{}")
            data_sheet["spec_sheet_url"] = spec_sheet_url
            self._conn.execute(
                "UPDATE asset_system_builds SET data_sheet_json = ? WHERE build_id = ?",
                (json.dumps(data_sheet), row["build_id"]),
            )
            self._conn.commit()
            return True

    # --- Travel Sessions & Transport Receipt Items ---

    def _deserialize_travel_session(self, row: dict[str, Any]) -> dict[str, Any]:
        d = dict(row)
        d["is_mock_location"] = bool(d.get("is_mock_location", 0))
        d["work_start_unlocked"] = bool(d.get("work_start_unlocked", 0))
        d["travel_duration_ms"] = int(d.get("travel_duration_ms") or 0)
        d["geofence_radius_m"] = float(d.get("geofence_radius_m") or 200.0)
        d["total_receipts_amount"] = round(float(d.get("total_receipts_amount") or 0.0), 2)
        d["receipts"] = self.list_transport_receipts(travel_id=d["travel_id"])
        return d

    def get_travel_session_by_id(self, travel_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM travel_sessions WHERE travel_id = ?",
                (travel_id,),
            ).fetchone()
            return self._deserialize_travel_session(dict(row)) if row else None

    def get_travel_session_by_job_card(self, job_card_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM travel_sessions WHERE job_card_id = ?",
                (job_card_id,),
            ).fetchone()
            return self._deserialize_travel_session(dict(row)) if row else None

    def get_travel_session_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM travel_sessions WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return self._deserialize_travel_session(dict(row)) if row else None

    def upsert_travel_session(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO travel_sessions (
                    travel_id, idempotency_key, job_card_id, asset_id, channel_id,
                    technician_id, technician_name,
                    departed_at_device, departed_monotonic_ms, departed_lat, departed_lng, departed_server_at,
                    arrived_at_device, arrived_monotonic_ms, arrived_lat, arrived_lng, arrived_accuracy_m, arrived_server_at,
                    travel_duration_ms,
                    site_lat, site_lng, geofence_radius_m, distance_to_site_m,
                    is_mock_location, geo_sync_status, geo_override_reason, geo_override_by,
                    work_start_unlocked, total_receipts_amount,
                    transport_min_amount, transport_max_amount, transport_range_status,
                    created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(job_card_id) DO UPDATE SET
                    asset_id = excluded.asset_id,
                    channel_id = excluded.channel_id,
                    technician_id = excluded.technician_id,
                    technician_name = excluded.technician_name,
                    departed_at_device = excluded.departed_at_device,
                    departed_monotonic_ms = excluded.departed_monotonic_ms,
                    departed_lat = excluded.departed_lat,
                    departed_lng = excluded.departed_lng,
                    departed_server_at = excluded.departed_server_at,
                    arrived_at_device = excluded.arrived_at_device,
                    arrived_monotonic_ms = excluded.arrived_monotonic_ms,
                    arrived_lat = excluded.arrived_lat,
                    arrived_lng = excluded.arrived_lng,
                    arrived_accuracy_m = excluded.arrived_accuracy_m,
                    arrived_server_at = excluded.arrived_server_at,
                    travel_duration_ms = excluded.travel_duration_ms,
                    site_lat = excluded.site_lat,
                    site_lng = excluded.site_lng,
                    geofence_radius_m = excluded.geofence_radius_m,
                    distance_to_site_m = excluded.distance_to_site_m,
                    is_mock_location = excluded.is_mock_location,
                    geo_sync_status = excluded.geo_sync_status,
                    geo_override_reason = excluded.geo_override_reason,
                    geo_override_by = excluded.geo_override_by,
                    work_start_unlocked = excluded.work_start_unlocked,
                    total_receipts_amount = excluded.total_receipts_amount,
                    transport_min_amount = excluded.transport_min_amount,
                    transport_max_amount = excluded.transport_max_amount,
                    transport_range_status = excluded.transport_range_status,
                    updated_at = excluded.updated_at
                """,
                (
                    record["travel_id"],
                    record["idempotency_key"],
                    record["job_card_id"],
                    record.get("asset_id"),
                    record["channel_id"],
                    record["technician_id"],
                    record.get("technician_name", ""),
                    to_iso(record["departed_at_device"]) if isinstance(record.get("departed_at_device"), datetime) else record.get("departed_at_device"),
                    record.get("departed_monotonic_ms"),
                    record.get("departed_lat"),
                    record.get("departed_lng"),
                    to_iso(record["departed_server_at"]) if isinstance(record.get("departed_server_at"), datetime) else record.get("departed_server_at"),
                    to_iso(record["arrived_at_device"]) if isinstance(record.get("arrived_at_device"), datetime) else record.get("arrived_at_device"),
                    record.get("arrived_monotonic_ms"),
                    record.get("arrived_lat"),
                    record.get("arrived_lng"),
                    record.get("arrived_accuracy_m"),
                    to_iso(record["arrived_server_at"]) if isinstance(record.get("arrived_server_at"), datetime) else record.get("arrived_server_at"),
                    int(record.get("travel_duration_ms") or 0),
                    record.get("site_lat"),
                    record.get("site_lng"),
                    float(record.get("geofence_radius_m") or 200.0),
                    record.get("distance_to_site_m"),
                    1 if record.get("is_mock_location") else 0,
                    record.get("geo_sync_status", "PENDING_SYNC"),
                    record.get("geo_override_reason"),
                    record.get("geo_override_by"),
                    1 if record.get("work_start_unlocked") else 0,
                    round(float(record.get("total_receipts_amount") or 0.0), 2),
                    record.get("transport_min_amount"),
                    record.get("transport_max_amount"),
                    record.get("transport_range_status", "WITHIN_RANGE"),
                    to_iso(record["created_at"]) if isinstance(record.get("created_at"), datetime) else record["created_at"],
                    to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else record["updated_at"],
                ),
            )
            self._conn.commit()
        return self.get_travel_session_by_job_card(record["job_card_id"])  # type: ignore[return-value]

    def get_transport_receipt(self, receipt_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM transport_receipt_items WHERE receipt_id = ?",
                (receipt_id,),
            ).fetchone()
            return dict(row) if row else None

    def get_transport_receipt_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM transport_receipt_items WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return dict(row) if row else None

    def list_transport_receipts(
        self,
        *,
        travel_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
    ) -> list[dict[str, Any]]:
        with self._lock:
            if travel_id:
                rows = self._conn.execute(
                    "SELECT * FROM transport_receipt_items WHERE travel_id = ? ORDER BY created_at ASC",
                    (travel_id,),
                ).fetchall()
            elif job_card_id:
                rows = self._conn.execute(
                    "SELECT * FROM transport_receipt_items WHERE job_card_id = ? ORDER BY created_at ASC",
                    (job_card_id,),
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM transport_receipt_items ORDER BY created_at DESC LIMIT 200"
                ).fetchall()
            return [dict(r) for r in rows]

    def create_transport_receipt_idempotent(self, record: dict[str, Any]) -> tuple[dict[str, Any], bool]:
        with self._lock:
            existing = self.get_transport_receipt_by_idempotency_key(record["idempotency_key"])
            if existing:
                return existing, True
            self._conn.execute(
                """
                INSERT INTO transport_receipt_items (
                    receipt_id, idempotency_key, travel_id, job_card_id,
                    amount, currency, category_label, note,
                    local_photo_uri, compressed_photo_uri, remote_photo_url, thumbnail_url,
                    storage_rel_path, captured_at_device, server_received_at, upload_status, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["receipt_id"],
                    record["idempotency_key"],
                    record["travel_id"],
                    record["job_card_id"],
                    round(float(record["amount"]), 2),
                    record.get("currency", "KES"),
                    record.get("category_label", "Other"),
                    record.get("note", ""),
                    record.get("local_photo_uri"),
                    record.get("compressed_photo_uri"),
                    record.get("remote_photo_url"),
                    record.get("thumbnail_url"),
                    record.get("storage_rel_path"),
                    to_iso(record["captured_at_device"]) if isinstance(record.get("captured_at_device"), datetime) else record["captured_at_device"],
                    to_iso(record["server_received_at"]) if isinstance(record.get("server_received_at"), datetime) else record["server_received_at"],
                    record.get("upload_status", "Synced"),
                    to_iso(record["created_at"]) if isinstance(record.get("created_at"), datetime) else record["created_at"],
                ),
            )
            self._conn.commit()
        return self.get_transport_receipt(record["receipt_id"]) or record, False

    def delete_transport_receipt(self, receipt_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute(
                "DELETE FROM transport_receipt_items WHERE receipt_id = ?",
                (receipt_id,),
            )
            self._conn.commit()
            return cur.rowcount > 0

    # ------------------------------------------------------------------
    # Locked Pre-Departure Part Orders & Additional Part Delivery Timers
    # ------------------------------------------------------------------

    @staticmethod
    def _deserialize_part_order_item(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        d["is_billable"] = bool(d.get("is_billable", 1))
        qty_val = float(d.get("qty", 0.0))
        ordered_raw = d.get("ordered_qty")
        ordered_val = float(ordered_raw) if ordered_raw is not None else qty_val
        d["qty"] = qty_val
        d["ordered_qty"] = ordered_val
        d["shortfall_qty"] = round(max(0.0, ordered_val - qty_val), 3)
        return d

    @staticmethod
    def _deserialize_delivery_timer(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        d["is_mock_location"] = bool(d.get("is_mock_location", 0))
        d["site_geo_matched"] = bool(d.get("site_geo_matched", 0))
        return d

    def get_part_order_item(self, part_order_line_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_part_order_items WHERE part_order_line_id = ?",
                (part_order_line_id,),
            ).fetchone()
        return self._deserialize_part_order_item(row) if row else None

    def get_part_order_item_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_part_order_items WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
        return self._deserialize_part_order_item(row) if row else None

    def list_part_order_items(self, job_card_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM job_part_order_items WHERE job_card_id = ? ORDER BY created_at ASC",
                (job_card_id,),
            ).fetchall()
        return [self._deserialize_part_order_item(r) for r in rows]

    def create_part_order_item_idempotent(self, record: dict[str, Any]) -> tuple[dict[str, Any], bool]:
        existing = self.get_part_order_item_by_idempotency_key(record["idempotency_key"])
        if existing is not None:
            return existing, True
        qty_val = float(record["qty"])
        ordered_val = float(record["ordered_qty"]) if record.get("ordered_qty") is not None else qty_val
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO job_part_order_items (
                    part_order_line_id, idempotency_key, job_card_id, asset_id,
                    origin_type, lock_state, approval_status,
                    erpnext_item_code, item_name, ordered_qty, qty, uom,
                    erp_unit_price, dashboard_unit_price, is_billable, coverage_type, line_subtotal,
                    photo_attachment_id, created_at_device, approved_by_id, approved_at_server,
                    rejection_reason, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["part_order_line_id"],
                    record["idempotency_key"],
                    record["job_card_id"],
                    record.get("asset_id"),
                    record["origin_type"],
                    record.get("lock_state", "DRAFT"),
                    record.get("approval_status", "NOT_REQUIRED"),
                    record["erpnext_item_code"],
                    record["item_name"],
                    ordered_val,
                    qty_val,
                    record.get("uom", "Nos"),
                    float(record.get("erp_unit_price", 0.0)),
                    float(record.get("dashboard_unit_price", 0.0)),
                    1 if record.get("is_billable", True) else 0,
                    record.get("coverage_type", "Billable"),
                    float(record.get("line_subtotal", 0.0)),
                    record.get("photo_attachment_id"),
                    to_iso(record["created_at_device"]) if isinstance(record.get("created_at_device"), datetime) else record["created_at_device"],
                    record.get("approved_by_id"),
                    to_iso(record["approved_at_server"]) if isinstance(record.get("approved_at_server"), datetime) else record.get("approved_at_server"),
                    record.get("rejection_reason"),
                    to_iso(record["created_at"]) if isinstance(record.get("created_at"), datetime) else record["created_at"],
                    to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else record["updated_at"],
                ),
            )
            self._conn.commit()
        return self.get_part_order_item(record["part_order_line_id"]) or record, False

    def update_part_order_item(self, record: dict[str, Any]) -> dict[str, Any]:
        qty_val = float(record["qty"])
        ordered_val = float(record["ordered_qty"]) if record.get("ordered_qty") is not None else qty_val
        with self._lock:
            self._conn.execute(
                """
                UPDATE job_part_order_items SET
                    lock_state = ?,
                    approval_status = ?,
                    item_name = ?,
                    ordered_qty = ?,
                    qty = ?,
                    uom = ?,
                    erp_unit_price = ?,
                    dashboard_unit_price = ?,
                    is_billable = ?,
                    coverage_type = ?,
                    line_subtotal = ?,
                    photo_attachment_id = ?,
                    approved_by_id = ?,
                    approved_at_server = ?,
                    rejection_reason = ?,
                    updated_at = ?
                WHERE part_order_line_id = ?
                """,
                (
                    record["lock_state"],
                    record["approval_status"],
                    record["item_name"],
                    ordered_val,
                    qty_val,
                    record.get("uom", "Nos"),
                    float(record.get("erp_unit_price", 0.0)),
                    float(record.get("dashboard_unit_price", 0.0)),
                    1 if record.get("is_billable", True) else 0,
                    record.get("coverage_type", "Billable"),
                    float(record.get("line_subtotal", 0.0)),
                    record.get("photo_attachment_id"),
                    record.get("approved_by_id"),
                    to_iso(record["approved_at_server"]) if isinstance(record.get("approved_at_server"), datetime) else record.get("approved_at_server"),
                    record.get("rejection_reason"),
                    to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else record["updated_at"],
                    record["part_order_line_id"],
                ),
            )
            self._conn.commit()
        return self.get_part_order_item(record["part_order_line_id"]) or record

    def delete_part_order_item(self, part_order_line_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute(
                "DELETE FROM job_part_order_items WHERE part_order_line_id = ?",
                (part_order_line_id,),
            )
            self._conn.commit()
            return cur.rowcount > 0

    def lock_baseline_part_order_items(self, job_card_id: str, updated_at: datetime) -> list[dict[str, Any]]:
        with self._lock:
            self._conn.execute(
                """
                UPDATE job_part_order_items
                SET lock_state = 'LOCKED_READ_ONLY',
                    approval_status = 'NOT_REQUIRED',
                    updated_at = ?
                WHERE job_card_id = ? AND origin_type = 'PRE_DEPARTURE_BASELINE'
                """,
                (to_iso(updated_at), job_card_id),
            )
            self._conn.commit()
        return self.list_part_order_items(job_card_id)

    def get_delivery_timer(self, delivery_timer_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM additional_part_delivery_timers WHERE delivery_timer_id = ?",
                (delivery_timer_id,),
            ).fetchone()
        return self._deserialize_delivery_timer(row) if row else None

    def get_delivery_timer_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM additional_part_delivery_timers WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
        return self._deserialize_delivery_timer(row) if row else None

    def get_delivery_timer_by_part_line(self, part_order_line_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM additional_part_delivery_timers WHERE part_order_line_id = ? LIMIT 1",
                (part_order_line_id,),
            ).fetchone()
        return self._deserialize_delivery_timer(row) if row else None

    def list_delivery_timers(self, job_card_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM additional_part_delivery_timers WHERE job_card_id = ? ORDER BY created_at ASC",
                (job_card_id,),
            ).fetchall()
        return [self._deserialize_delivery_timer(r) for r in rows]

    def create_delivery_timer_idempotent(self, record: dict[str, Any]) -> tuple[dict[str, Any], bool]:
        existing = self.get_delivery_timer_by_idempotency_key(record["idempotency_key"])
        if existing is not None:
            return existing, True
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO additional_part_delivery_timers (
                    delivery_timer_id, idempotency_key, job_card_id, part_order_line_id,
                    asset_id, channel_id, timer_status,
                    started_at_device, started_monotonic_ms, started_at_server,
                    arrived_at_device, arrived_monotonic_ms, arrived_at_server, elapsed_delivery_ms,
                    site_lat, site_lng, geofence_radius_m,
                    arrival_lat, arrival_lng, arrival_accuracy_m, distance_to_site_m,
                    is_mock_location, site_geo_matched, geo_override_reason, geo_override_by,
                    received_by_name, received_by_role_or_id,
                    delivery_pricing_mode, delivery_rate, delivery_base_fee, delivery_billable_amount,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["delivery_timer_id"],
                    record["idempotency_key"],
                    record["job_card_id"],
                    record["part_order_line_id"],
                    record.get("asset_id"),
                    record["channel_id"],
                    record.get("timer_status", "RUNNING_TO_SITE"),
                    to_iso(record["started_at_device"]) if isinstance(record.get("started_at_device"), datetime) else record.get("started_at_device"),
                    record.get("started_monotonic_ms"),
                    to_iso(record["started_at_server"]) if isinstance(record.get("started_at_server"), datetime) else record.get("started_at_server"),
                    to_iso(record["arrived_at_device"]) if isinstance(record.get("arrived_at_device"), datetime) else record.get("arrived_at_device"),
                    record.get("arrived_monotonic_ms"),
                    to_iso(record["arrived_at_server"]) if isinstance(record.get("arrived_at_server"), datetime) else record.get("arrived_at_server"),
                    int(record.get("elapsed_delivery_ms", 0)),
                    record.get("site_lat"),
                    record.get("site_lng"),
                    float(record.get("geofence_radius_m", 200.0)),
                    record.get("arrival_lat"),
                    record.get("arrival_lng"),
                    record.get("arrival_accuracy_m"),
                    record.get("distance_to_site_m"),
                    1 if record.get("is_mock_location", False) else 0,
                    1 if record.get("site_geo_matched", False) else 0,
                    record.get("geo_override_reason"),
                    record.get("geo_override_by"),
                    record.get("received_by_name"),
                    record.get("received_by_role_or_id"),
                    record.get("delivery_pricing_mode", "PER_HOUR"),
                    float(record.get("delivery_rate", 1500.0)),
                    float(record.get("delivery_base_fee", 0.0)),
                    float(record.get("delivery_billable_amount", 0.0)),
                    to_iso(record["created_at"]) if isinstance(record.get("created_at"), datetime) else record["created_at"],
                    to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else record["updated_at"],
                ),
            )
            self._conn.commit()
        return self.get_delivery_timer(record["delivery_timer_id"]) or record, False

    def update_delivery_timer(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                UPDATE additional_part_delivery_timers SET
                    timer_status = ?,
                    arrived_at_device = ?,
                    arrived_monotonic_ms = ?,
                    arrived_at_server = ?,
                    elapsed_delivery_ms = ?,
                    site_lat = ?,
                    site_lng = ?,
                    geofence_radius_m = ?,
                    arrival_lat = ?,
                    arrival_lng = ?,
                    arrival_accuracy_m = ?,
                    distance_to_site_m = ?,
                    is_mock_location = ?,
                    site_geo_matched = ?,
                    geo_override_reason = ?,
                    geo_override_by = ?,
                    received_by_name = ?,
                    received_by_role_or_id = ?,
                    delivery_pricing_mode = ?,
                    delivery_rate = ?,
                    delivery_base_fee = ?,
                    delivery_billable_amount = ?,
                    updated_at = ?
                WHERE delivery_timer_id = ?
                """,
                (
                    record["timer_status"],
                    to_iso(record["arrived_at_device"]) if isinstance(record.get("arrived_at_device"), datetime) else record.get("arrived_at_device"),
                    record.get("arrived_monotonic_ms"),
                    to_iso(record["arrived_at_server"]) if isinstance(record.get("arrived_at_server"), datetime) else record.get("arrived_at_server"),
                    int(record.get("elapsed_delivery_ms", 0)),
                    record.get("site_lat"),
                    record.get("site_lng"),
                    float(record.get("geofence_radius_m", 200.0)),
                    record.get("arrival_lat"),
                    record.get("arrival_lng"),
                    record.get("arrival_accuracy_m"),
                    record.get("distance_to_site_m"),
                    1 if record.get("is_mock_location", False) else 0,
                    1 if record.get("site_geo_matched", False) else 0,
                    record.get("geo_override_reason"),
                    record.get("geo_override_by"),
                    record.get("received_by_name"),
                    record.get("received_by_role_or_id"),
                    record.get("delivery_pricing_mode", "PER_HOUR"),
                    float(record.get("delivery_rate", 1500.0)),
                    float(record.get("delivery_base_fee", 0.0)),
                    float(record.get("delivery_billable_amount", 0.0)),
                    to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else record["updated_at"],
                    record["delivery_timer_id"],
                ),
            )
            self._conn.commit()
        return self.get_delivery_timer(record["delivery_timer_id"]) or record

    # --- Locked Pre-Departure Work Done, Dashboard-Priced New Work Orders & Photo-Gated Completion ---

    @staticmethod
    def _deserialize_work_done_item(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        d["qty"] = float(d.get("qty") or 1.0)
        d["unit_rate"] = float(d["unit_rate"]) if d.get("unit_rate") is not None else None
        d["is_billable"] = bool(d.get("is_billable"))
        d["line_total"] = float(d.get("line_total") or 0.0)
        d["completed_monotonic_ms"] = int(d.get("completed_monotonic_ms") or 0)
        return d

    def get_work_done_item(self, work_item_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_work_done_items WHERE work_item_id = ?",
                (work_item_id,),
            ).fetchone()
        return self._deserialize_work_done_item(row) if row else None

    def get_work_done_item_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_work_done_items WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
        return self._deserialize_work_done_item(row) if row else None

    def list_work_done_items(self, job_card_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM job_work_done_items WHERE job_card_id = ? ORDER BY created_at ASC",
                (job_card_id,),
            ).fetchall()
        return [self._deserialize_work_done_item(r) for r in rows]

    def create_work_done_item(self, record: dict[str, Any]) -> tuple[dict[str, Any], bool]:
        existing = self.get_work_done_item_by_idempotency_key(record["idempotency_key"])
        if existing:
            return existing, True
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO job_work_done_items (
                    work_item_id, idempotency_key, job_card_id, asset_id, channel_id,
                    origin_type, lock_state, approval_status,
                    title, description, category, service_item_code,
                    qty, unit_rate, is_billable, coverage_type, line_total,
                    request_evidence_photo_id, requested_by_tech_id, requested_at_device,
                    approved_by_admin_id, approved_at_server, rejection_reason,
                    completion_status, completion_photo_id, completion_photo_local_uri,
                    completion_photo_remote_url, completed_by_tech_id, completed_at_device,
                    completed_monotonic_ms, completed_at_server,
                    linked_prompt_id, linked_filter_unit_id,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                )
                """,
                (
                    record["work_item_id"],
                    record["idempotency_key"],
                    record["job_card_id"],
                    record.get("asset_id"),
                    record["channel_id"],
                    record["origin_type"],
                    record.get("lock_state", "DRAFT"),
                    record.get("approval_status", "NOT_REQUIRED"),
                    record["title"],
                    record.get("description", ""),
                    record.get("category", "Service"),
                    record.get("service_item_code", "SVC-WORK"),
                    float(record.get("qty", 1.0)),
                    float(record["unit_rate"]) if record.get("unit_rate") is not None else None,
                    1 if record.get("is_billable", True) else 0,
                    record.get("coverage_type", "Billable"),
                    float(record.get("line_total", 0.0)),
                    record.get("request_evidence_photo_id"),
                    record.get("requested_by_tech_id"),
                    to_iso(record["requested_at_device"]) if isinstance(record.get("requested_at_device"), datetime) else record.get("requested_at_device"),
                    record.get("approved_by_admin_id"),
                    to_iso(record["approved_at_server"]) if isinstance(record.get("approved_at_server"), datetime) else record.get("approved_at_server"),
                    record.get("rejection_reason"),
                    record.get("completion_status", "PENDING"),
                    record.get("completion_photo_id"),
                    record.get("completion_photo_local_uri"),
                    record.get("completion_photo_remote_url"),
                    record.get("completed_by_tech_id"),
                    to_iso(record["completed_at_device"]) if isinstance(record.get("completed_at_device"), datetime) else record.get("completed_at_device"),
                    int(record.get("completed_monotonic_ms", 0)),
                    to_iso(record["completed_at_server"]) if isinstance(record.get("completed_at_server"), datetime) else record.get("completed_at_server"),
                    record.get("linked_prompt_id"),
                    record.get("linked_filter_unit_id"),
                    to_iso(record["created_at"]) if isinstance(record.get("created_at"), datetime) else record["created_at"],
                    to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else record["updated_at"],
                ),
            )
            self._conn.commit()
        return self.get_work_done_item(record["work_item_id"]) or record, False

    def update_work_done_item(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                UPDATE job_work_done_items SET
                    lock_state = ?,
                    approval_status = ?,
                    title = ?,
                    description = ?,
                    category = ?,
                    service_item_code = ?,
                    qty = ?,
                    unit_rate = ?,
                    is_billable = ?,
                    coverage_type = ?,
                    line_total = ?,
                    request_evidence_photo_id = ?,
                    approved_by_admin_id = ?,
                    approved_at_server = ?,
                    rejection_reason = ?,
                    completion_status = ?,
                    completion_photo_id = ?,
                    completion_photo_local_uri = ?,
                    completion_photo_remote_url = ?,
                    completed_by_tech_id = ?,
                    completed_at_device = ?,
                    completed_monotonic_ms = ?,
                    completed_at_server = ?,
                    linked_prompt_id = ?,
                    linked_filter_unit_id = ?,
                    updated_at = ?
                WHERE work_item_id = ?
                """,
                (
                    record["lock_state"],
                    record["approval_status"],
                    record["title"],
                    record.get("description", ""),
                    record.get("category", "Service"),
                    record.get("service_item_code", "SVC-WORK"),
                    float(record.get("qty", 1.0)),
                    float(record["unit_rate"]) if record.get("unit_rate") is not None else None,
                    1 if record.get("is_billable", True) else 0,
                    record.get("coverage_type", "Billable"),
                    float(record.get("line_total", 0.0)),
                    record.get("request_evidence_photo_id"),
                    record.get("approved_by_admin_id"),
                    to_iso(record["approved_at_server"]) if isinstance(record.get("approved_at_server"), datetime) else record.get("approved_at_server"),
                    record.get("rejection_reason"),
                    record.get("completion_status", "PENDING"),
                    record.get("completion_photo_id"),
                    record.get("completion_photo_local_uri"),
                    record.get("completion_photo_remote_url"),
                    record.get("completed_by_tech_id"),
                    to_iso(record["completed_at_device"]) if isinstance(record.get("completed_at_device"), datetime) else record.get("completed_at_device"),
                    int(record.get("completed_monotonic_ms", 0)),
                    to_iso(record["completed_at_server"]) if isinstance(record.get("completed_at_server"), datetime) else record.get("completed_at_server"),
                    record.get("linked_prompt_id"),
                    record.get("linked_filter_unit_id"),
                    to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else record["updated_at"],
                    record["work_item_id"],
                ),
            )
            self._conn.commit()
        return self.get_work_done_item(record["work_item_id"]) or record

    def delete_work_done_item(self, work_item_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute(
                "DELETE FROM job_work_done_items WHERE work_item_id = ?",
                (work_item_id,),
            )
            self._conn.commit()
            return cur.rowcount > 0

    def lock_pre_departure_work_done_items(self, job_card_id: str, now: datetime) -> list[dict[str, Any]]:
        now_iso = to_iso(now)
        with self._lock:
            self._conn.execute(
                """
                UPDATE job_work_done_items
                SET lock_state = 'LOCKED_READ_ONLY',
                    approval_status = 'NOT_REQUIRED',
                    updated_at = ?
                WHERE job_card_id = ? AND origin_type = 'PRE_DEPARTURE_BASELINE'
                """,
                (now_iso, job_card_id),
            )
            self._conn.commit()
        return self.list_work_done_items(job_card_id)

    def reset_job_card_related_records(self, job_card_id: str) -> dict[str, int]:
        """Removes all progress/execution child rows for a Job Card so it starts fresh in Assigned state."""
        deleted: dict[str, int] = {}
        tables = (
            "travel_sessions",
            "transport_receipt_items",
            "job_part_order_items",
            "additional_part_delivery_timers",
            "job_work_done_items",
            "erpnext_stock_entries",
            "erpnext_sales_invoices",
        )
        with self._lock:
            for table in tables:
                cur = self._conn.execute(
                    f"DELETE FROM {table} WHERE job_card_id = ?",
                    (job_card_id,),
                )
                deleted[table] = int(cur.rowcount or 0)
            self._conn.execute(
                """
                UPDATE job_cards
                SET erpnext_stock_entry_id = NULL,
                    erpnext_sales_invoice_id = NULL
                WHERE id = ?
                """,
                (job_card_id,),
            )
            self._conn.commit()
        return deleted

    def delete_job_card(
        self,
        job_card_id: str,
        channel_id: Optional[str] = None,
    ) -> dict[str, Any]:
        """Permanently deletes a Job Card and its owned child records.
        - Standalone JOB_CARD-scoped channels (#job-<no>) and all their messages are deleted.
        - Shared ASSET-scoped channels (#asset-<id>) are preserved: stale automated ENGINE_PROGRAM
          cards belonging exclusively to the deleted Job Card are removed while human messages
          and asset gallery attachments are preserved (with job_card_id unlinked)."""
        deleted: dict[str, Any] = {}
        child_tables = (
            "inventory_manager_notifications",
            "erpnext_material_requests",
            "inventory_part_requests",
            "transport_receipt_items",
            "travel_sessions",
            "additional_part_delivery_timers",
            "job_part_order_items",
            "job_work_done_items",
            "erpnext_stock_entries",
            "erpnext_sales_invoices",
            "realtime_events",
        )
        with self._lock:
            for table in child_tables:
                cur = self._conn.execute(
                    f"DELETE FROM {table} WHERE job_card_id = ?",
                    (job_card_id,),
                )
                deleted[table] = int(cur.rowcount or 0)

            # Remove standalone JOB_CARD-scoped channels & all their messages
            if channel_id:
                standalone_rows = self._conn.execute(
                    """
                    SELECT channel_id FROM asset_chat_channels
                    WHERE channel_scope = 'JOB_CARD'
                      AND (job_card_id = ? OR channel_id = ?)
                    """,
                    (job_card_id, channel_id),
                ).fetchall()
            else:
                standalone_rows = self._conn.execute(
                    "SELECT channel_id FROM asset_chat_channels WHERE channel_scope = 'JOB_CARD' AND job_card_id = ?",
                    (job_card_id,),
                ).fetchall()
            standalone_ids = [str(r["channel_id"]) for r in standalone_rows]
            standalone_msgs_deleted = 0
            for cid in standalone_ids:
                cur = self._conn.execute("DELETE FROM chat_messages WHERE channel_id = ?", (cid,))
                standalone_msgs_deleted += int(cur.rowcount or 0)
                self._conn.execute("DELETE FROM asset_chat_channels WHERE channel_id = ?", (cid,))
            deleted["standalone_chat_channels"] = len(standalone_ids)
            deleted["standalone_chat_messages"] = standalone_msgs_deleted
            deleted["deleted_channel_ids"] = standalone_ids

            # In shared ASSET channels, remove stale automated ENGINE_PROGRAM cards tied exclusively
            # to this deleted Job Card while preserving human messages and asset media attachments.
            engine_msg_rows = self._conn.execute(
                """
                SELECT message_id FROM chat_messages
                WHERE job_card_id = ? AND sender_type = 'ENGINE_PROGRAM'
                """,
                (job_card_id,),
            ).fetchall()
            engine_msg_ids = [str(r["message_id"]) for r in engine_msg_rows]
            if engine_msg_ids:
                placeholders = ",".join("?" for _ in engine_msg_ids)
                self._conn.execute(
                    f"UPDATE chat_messages SET parent_message_id = NULL WHERE parent_message_id IN ({placeholders})",
                    engine_msg_ids,
                )
                self._conn.execute(
                    f"UPDATE job_attachments SET chat_message_id = NULL WHERE chat_message_id IN ({placeholders})",
                    engine_msg_ids,
                )
                cur = self._conn.execute(
                    f"DELETE FROM chat_messages WHERE message_id IN ({placeholders})",
                    engine_msg_ids,
                )
                deleted["deleted_asset_engine_messages"] = int(cur.rowcount or 0)
            else:
                deleted["deleted_asset_engine_messages"] = 0

            # Unlink any remaining human chat messages, attachments, filter resets, and prompts
            cur = self._conn.execute(
                "UPDATE chat_messages SET job_card_id = NULL WHERE job_card_id = ?",
                (job_card_id,),
            )
            deleted["unlinked_chat_messages"] = int(cur.rowcount or 0)
            cur = self._conn.execute(
                "UPDATE job_attachments SET job_card_id = NULL WHERE job_card_id = ?",
                (job_card_id,),
            )
            deleted["unlinked_job_attachments"] = int(cur.rowcount or 0)
            self._conn.execute(
                "UPDATE asset_filter_units SET last_reset_job_card_id = NULL WHERE last_reset_job_card_id = ?",
                (job_card_id,),
            )
            self._conn.execute(
                "UPDATE admin_action_prompts SET linked_job_card_id = NULL WHERE linked_job_card_id = ?",
                (job_card_id,),
            )
            self._conn.execute(
                "UPDATE job_card_quotations SET job_card_id = NULL WHERE job_card_id = ?",
                (job_card_id,),
            )
            self._conn.execute(
                """
                UPDATE legacy_client_assets
                SET linked_job_card_id = NULL,
                    linked_job_card_no = NULL,
                    follow_up_status = CASE
                        WHEN follow_up_status = 'JOB_CARD_CREATED' THEN 'OPEN'
                        ELSE follow_up_status
                    END
                WHERE linked_job_card_id = ?
                """,
                (job_card_id,),
            )

            cur = self._conn.execute("DELETE FROM job_cards WHERE id = ?", (job_card_id,))
            deleted["job_cards"] = int(cur.rowcount or 0)
            self._conn.commit()
        return deleted

    # ------------------------------------------------------------------
    # Persisted Client Job Card Quotations & Follow-Up Expiry Tracking
    # ------------------------------------------------------------------

    @staticmethod
    def _deserialize_quotation(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        d["subtotal_kes"] = float(d.get("subtotal_kes") or 0.0)
        d["tax_rate_pct"] = float(d.get("tax_rate_pct") or 0.0)
        d["tax_amount_kes"] = float(d.get("tax_amount_kes") or 0.0)
        d["discount_kes"] = float(d.get("discount_kes") or 0.0)
        d["grand_total_kes"] = float(d.get("grand_total_kes") or 0.0)
        d["valid_days"] = int(d.get("valid_days") or 14)
        d["feedback_history"] = json.loads(d.pop("feedback_history_json", "[]") or "[]")
        d["request_payload"] = json.loads(d.pop("request_payload_json", "{}") or "{}")
        return d

    def get_job_card_quotation(self, quote_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_card_quotations WHERE quote_id = ?",
                (quote_id,),
            ).fetchone()
        return self._deserialize_quotation(row) if row else None

    def get_job_card_quotation_by_number(self, quote_number: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM job_card_quotations WHERE quote_number = ?",
                (quote_number,),
            ).fetchone()
        return self._deserialize_quotation(row) if row else None

    def upsert_job_card_quotation(self, record: dict[str, Any]) -> dict[str, Any]:
        issued_iso = to_iso(record["issued_at"]) if isinstance(record.get("issued_at"), datetime) else str(record["issued_at"])
        valid_iso = to_iso(record["valid_until"]) if isinstance(record.get("valid_until"), datetime) else str(record["valid_until"])
        next_rem = record.get("next_reminder_at")
        next_rem_iso = to_iso(next_rem) if isinstance(next_rem, datetime) else next_rem
        created_iso = to_iso(record["created_at"]) if isinstance(record.get("created_at"), datetime) else str(record["created_at"])
        updated_iso = to_iso(record["updated_at"]) if isinstance(record.get("updated_at"), datetime) else str(record["updated_at"])

        with self._lock:
            self._conn.execute(
                """
                INSERT INTO job_card_quotations (
                    quote_id, quote_number, job_card_id, job_card_no, asset_id, asset_name,
                    customer_name, erpnext_customer_id, site_name, site_location, job_type,
                    printing_mode, subtotal_kes, tax_rate_pct, tax_amount_kes, discount_kes,
                    grand_total_kes, valid_days, issued_at, valid_until, lpo_number, status,
                    follow_up_outcome, client_feedback, next_reminder_at, contact_name,
                    contact_phone, feedback_history_json, request_payload_json,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(quote_number) DO UPDATE SET
                    job_card_id = COALESCE(excluded.job_card_id, job_card_quotations.job_card_id),
                    job_card_no = COALESCE(excluded.job_card_no, job_card_quotations.job_card_no),
                    asset_id = COALESCE(excluded.asset_id, job_card_quotations.asset_id),
                    asset_name = excluded.asset_name,
                    customer_name = excluded.customer_name,
                    erpnext_customer_id = COALESCE(excluded.erpnext_customer_id, job_card_quotations.erpnext_customer_id),
                    site_name = COALESCE(excluded.site_name, job_card_quotations.site_name),
                    site_location = COALESCE(excluded.site_location, job_card_quotations.site_location),
                    job_type = excluded.job_type,
                    printing_mode = excluded.printing_mode,
                    subtotal_kes = excluded.subtotal_kes,
                    tax_rate_pct = excluded.tax_rate_pct,
                    tax_amount_kes = excluded.tax_amount_kes,
                    discount_kes = excluded.discount_kes,
                    grand_total_kes = excluded.grand_total_kes,
                    valid_days = excluded.valid_days,
                    issued_at = excluded.issued_at,
                    valid_until = excluded.valid_until,
                    lpo_number = CASE
                        WHEN excluded.lpo_number != '' THEN excluded.lpo_number
                        ELSE job_card_quotations.lpo_number
                    END,
                    next_reminder_at = COALESCE(job_card_quotations.next_reminder_at, excluded.next_reminder_at),
                    request_payload_json = excluded.request_payload_json,
                    updated_at = excluded.updated_at
                """,
                (
                    record["quote_id"],
                    record["quote_number"],
                    record.get("job_card_id"),
                    record.get("job_card_no"),
                    record.get("asset_id"),
                    record.get("asset_name", ""),
                    record["customer_name"],
                    record.get("erpnext_customer_id"),
                    record.get("site_name"),
                    record.get("site_location"),
                    record.get("job_type", ""),
                    record.get("printing_mode", "ITEMIZED"),
                    float(record.get("subtotal_kes", 0.0)),
                    float(record.get("tax_rate_pct", 0.0)),
                    float(record.get("tax_amount_kes", 0.0)),
                    float(record.get("discount_kes", 0.0)),
                    float(record.get("grand_total_kes", 0.0)),
                    int(record.get("valid_days", 14)),
                    issued_iso,
                    valid_iso,
                    str(record.get("lpo_number") or ""),
                    record.get("status", "SENT"),
                    record.get("follow_up_outcome", "PENDING_CALL"),
                    record.get("client_feedback", ""),
                    next_rem_iso,
                    record.get("contact_name", ""),
                    record.get("contact_phone", ""),
                    json.dumps(record.get("feedback_history", [])),
                    json.dumps(record.get("request_payload", {})),
                    created_iso,
                    updated_iso,
                ),
            )
            self._conn.commit()
        return self.get_job_card_quotation_by_number(record["quote_number"]) or record

    def list_job_card_quotations(
        self,
        *,
        status: Optional[str] = None,
        asset_id: Optional[str] = None,
        job_card_id: Optional[str] = None,
        limit: int = 200,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if status:
            clauses.append("status = ?")
            params.append(status)
        if asset_id:
            clauses.append("asset_id = ?")
            params.append(asset_id)
        if job_card_id:
            clauses.append("job_card_id = ?")
            params.append(job_card_id)
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(limit)
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM job_card_quotations {where} ORDER BY valid_until ASC, updated_at DESC LIMIT ?",
                params,
            ).fetchall()
        return [self._deserialize_quotation(r) for r in rows]

    def update_job_card_quotation_follow_up(
        self,
        *,
        quote_id: str,
        updated_at: datetime,
        status: Optional[str] = None,
        lpo_number: Optional[str] = None,
        follow_up_outcome: Optional[str] = None,
        client_feedback: Optional[str] = None,
        next_reminder_at: Optional[datetime] = None,
        clear_next_reminder: bool = False,
        contact_name: Optional[str] = None,
        contact_phone: Optional[str] = None,
        feedback_entry: Optional[dict[str, Any]] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            existing_row = self._conn.execute(
                "SELECT status, lpo_number, feedback_history_json, next_reminder_at, request_payload_json "
                "FROM job_card_quotations WHERE quote_id = ?",
                (quote_id,),
            ).fetchone()
            if not existing_row:
                return None

            history = json.loads(existing_row["feedback_history_json"] or "[]")
            if feedback_entry is not None:
                history.append(feedback_entry)

            resolved_next_rem: Optional[str]
            if clear_next_reminder:
                resolved_next_rem = None
            elif next_reminder_at is not None:
                resolved_next_rem = to_iso(next_reminder_at)
            else:
                resolved_next_rem = existing_row["next_reminder_at"]

            resolved_lpo = lpo_number.strip() if lpo_number is not None else str(existing_row["lpo_number"] or "")
            payload = json.loads(existing_row["request_payload_json"] or "{}")
            if lpo_number is not None:
                payload["lpo_number"] = resolved_lpo or None

            self._conn.execute(
                """
                UPDATE job_card_quotations
                SET status = COALESCE(?, status),
                    lpo_number = ?,
                    follow_up_outcome = COALESCE(?, follow_up_outcome),
                    client_feedback = COALESCE(?, client_feedback),
                    next_reminder_at = ?,
                    contact_name = COALESCE(?, contact_name),
                    contact_phone = COALESCE(?, contact_phone),
                    feedback_history_json = ?,
                    request_payload_json = ?,
                    updated_at = ?
                WHERE quote_id = ?
                """,
                (
                    status,
                    resolved_lpo,
                    follow_up_outcome,
                    client_feedback,
                    resolved_next_rem,
                    contact_name,
                    contact_phone,
                    json.dumps(history),
                    json.dumps(payload),
                    to_iso(updated_at),
                    quote_id,
                ),
            )
            self._conn.commit()
        return self.get_job_card_quotation(quote_id)

    # -----------------------------------------------------------------------
    # Legacy Client & Service History Registry (Follow-Up Center Import)
    # -----------------------------------------------------------------------

    def _deserialize_legacy_service(self, row: sqlite3.Row) -> dict[str, Any]:
        return {
            "record_id": row["record_id"],
            "legacy_client_id": row["legacy_client_id"],
            "source_service_id": row["source_service_id"] or "",
            "service_date": row["service_date"],
            "due_date": row["due_date"],
            "raw_service_date": row["raw_service_date"] or "",
            "raw_due_date": row["raw_due_date"] or "",
            "date_repaired": bool(row["date_repaired"]),
            "date_repair_note": row["date_repair_note"] or "",
            "components_changed": row["components_changed"] or "",
            "last_service_done": row["last_service_done"] or "",
            "machine_report": row["machine_report"] or "",
            "extracted_telemetry": json.loads(row["extracted_telemetry_json"] or "{}"),
            "total_amount": float(row["total_amount"] or 0.0),
            "amount_paid": float(row["amount_paid"] or 0.0),
            "amount_due": float(row["amount_due"] or 0.0),
            "payment_status": row["payment_status"] or "Paid",
            "created_at": row["created_at"],
        }

    def _deserialize_legacy_client(
        self,
        row: sqlite3.Row,
        services: Optional[list[dict[str, Any]]] = None,
    ) -> dict[str, Any]:
        return {
            "legacy_client_id": row["legacy_client_id"],
            "source_exported_at": row["source_exported_at"],
            "source_user_id": row["source_user_id"] or "",
            "client_name": row["client_name"],
            "contact_name": row["contact_name"] or "",
            "primary_phone": row["primary_phone"] or "",
            "secondary_phone": row["secondary_phone"] or "",
            "raw_phone": row["raw_phone"] or "",
            "site_location": row["site_location"] or "Pending",
            "raw_machine_type": row["raw_machine_type"] or "",
            "normalized_system_type": row["normalized_system_type"] or "Custom System",
            "capacity_lph": row["capacity_lph"],
            "duplicate_group_key": row["duplicate_group_key"] or "",
            "latest_service_date": row["latest_service_date"],
            "next_due_date": row["next_due_date"],
            "latest_service_summary": row["latest_service_summary"] or "",
            "latest_machine_report": row["latest_machine_report"] or "",
            "open_recommendation_text": row["open_recommendation_text"] or "",
            "has_open_fault": bool(row["has_open_fault"]),
            "pending_balance_kes": float(row["pending_balance_kes"] or 0.0),
            "service_count": int(row["service_count"] or 0),
            "data_quality_flags": json.loads(row["data_quality_flags_json"] or "[]"),
            "follow_up_status": row["follow_up_status"] or "OPEN",
            "follow_up_outcome": row["follow_up_outcome"] or "PENDING_CALL",
            "client_feedback": row["client_feedback"] or "",
            "next_reminder_at": row["next_reminder_at"],
            "feedback_history": json.loads(row["feedback_history_json"] or "[]"),
            "linked_job_card_id": row["linked_job_card_id"],
            "linked_job_card_no": row["linked_job_card_no"],
            "promoted_asset_id": row["promoted_asset_id"],
            "source_created_at": row["source_created_at"],
            "source_updated_at": row["source_updated_at"],
            "imported_at": row["imported_at"],
            "updated_at": row["updated_at"],
            "services": services if services is not None else [],
        }

    def list_legacy_client_ids(self) -> list[str]:
        with self._lock:
            rows = self._conn.execute("SELECT legacy_client_id FROM legacy_client_assets").fetchall()
        return [str(r["legacy_client_id"]) for r in rows]

    def upsert_legacy_client_with_services(
        self,
        *,
        client_record: dict[str, Any],
        services: list[dict[str, Any]],
        now_utc: datetime,
    ) -> dict[str, Any]:
        now_iso = to_iso(now_utc)
        cid = str(client_record["legacy_client_id"])
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO legacy_client_assets (
                    legacy_client_id, source_exported_at, source_user_id, client_name,
                    contact_name, primary_phone, secondary_phone, raw_phone,
                    site_location, raw_machine_type, normalized_system_type, capacity_lph,
                    duplicate_group_key, latest_service_date, next_due_date,
                    latest_service_summary, latest_machine_report, open_recommendation_text,
                    has_open_fault, pending_balance_kes, service_count, data_quality_flags_json,
                    follow_up_status, follow_up_outcome, client_feedback, next_reminder_at,
                    feedback_history_json, linked_job_card_id, linked_job_card_no, promoted_asset_id,
                    source_created_at, source_updated_at, imported_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', 'PENDING_CALL', '', NULL, '[]', NULL, NULL, NULL, ?, ?, ?, ?)
                ON CONFLICT(legacy_client_id) DO UPDATE SET
                    source_exported_at = excluded.source_exported_at,
                    source_user_id = excluded.source_user_id,
                    raw_machine_type = excluded.raw_machine_type,
                    capacity_lph = COALESCE(excluded.capacity_lph, legacy_client_assets.capacity_lph),
                    latest_service_date = excluded.latest_service_date,
                    next_due_date = COALESCE(legacy_client_assets.next_due_date, excluded.next_due_date),
                    latest_service_summary = excluded.latest_service_summary,
                    latest_machine_report = excluded.latest_machine_report,
                    service_count = excluded.service_count,
                    source_created_at = excluded.source_created_at,
                    source_updated_at = excluded.source_updated_at,
                    updated_at = excluded.updated_at
                """,
                (
                    cid,
                    client_record.get("source_exported_at"),
                    client_record.get("source_user_id", ""),
                    client_record["client_name"],
                    client_record.get("contact_name", ""),
                    client_record.get("primary_phone", ""),
                    client_record.get("secondary_phone", ""),
                    client_record.get("raw_phone", ""),
                    client_record.get("site_location", "Pending"),
                    client_record.get("raw_machine_type", ""),
                    client_record.get("normalized_system_type", "Custom System"),
                    client_record.get("capacity_lph"),
                    client_record.get("duplicate_group_key", ""),
                    client_record.get("latest_service_date"),
                    client_record.get("next_due_date"),
                    client_record.get("latest_service_summary", ""),
                    client_record.get("latest_machine_report", ""),
                    client_record.get("open_recommendation_text", ""),
                    1 if client_record.get("has_open_fault") else 0,
                    float(client_record.get("pending_balance_kes") or 0.0),
                    int(client_record.get("service_count") or len(services)),
                    json.dumps(client_record.get("data_quality_flags") or []),
                    client_record.get("source_created_at"),
                    client_record.get("source_updated_at"),
                    now_iso,
                    now_iso,
                ),
            )

            self._conn.execute("DELETE FROM legacy_service_records WHERE legacy_client_id = ?", (cid,))
            for srv in services:
                self._conn.execute(
                    """
                    INSERT INTO legacy_service_records (
                        record_id, legacy_client_id, source_service_id, service_date, due_date,
                        raw_service_date, raw_due_date, date_repaired, date_repair_note,
                        components_changed, last_service_done, machine_report,
                        extracted_telemetry_json, total_amount, amount_paid, amount_due,
                        payment_status, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        srv["record_id"],
                        cid,
                        srv.get("source_service_id", ""),
                        srv.get("service_date"),
                        srv.get("due_date"),
                        srv.get("raw_service_date", ""),
                        srv.get("raw_due_date", ""),
                        1 if srv.get("date_repaired") else 0,
                        srv.get("date_repair_note", ""),
                        srv.get("components_changed", ""),
                        srv.get("last_service_done", ""),
                        srv.get("machine_report", ""),
                        json.dumps(srv.get("extracted_telemetry") or {}),
                        float(srv.get("total_amount") or 0.0),
                        float(srv.get("amount_paid") or 0.0),
                        float(srv.get("amount_due") or 0.0),
                        srv.get("payment_status", "Paid"),
                        now_iso,
                    ),
                )
            self._conn.commit()
        return self.get_legacy_client(cid, include_services=True) or client_record

    def get_legacy_client(
        self,
        legacy_client_id: str,
        *,
        include_services: bool = True,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM legacy_client_assets WHERE legacy_client_id = ?",
                (legacy_client_id,),
            ).fetchone()
            if not row:
                return None
            services: list[dict[str, Any]] = []
            if include_services:
                srows = self._conn.execute(
                    """
                    SELECT * FROM legacy_service_records
                    WHERE legacy_client_id = ?
                    ORDER BY service_date DESC, source_service_id DESC
                    """,
                    (legacy_client_id,),
                ).fetchall()
                services = [self._deserialize_legacy_service(s) for s in srows]
        return self._deserialize_legacy_client(row, services=services)

    def list_legacy_clients(self, *, include_services: bool = True) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM legacy_client_assets ORDER BY next_due_date ASC, client_name ASC"
            ).fetchall()
            services_by_client: dict[str, list[dict[str, Any]]] = {}
            if include_services and rows:
                srows = self._conn.execute(
                    "SELECT * FROM legacy_service_records ORDER BY service_date DESC, source_service_id DESC"
                ).fetchall()
                for srow in srows:
                    item = self._deserialize_legacy_service(srow)
                    services_by_client.setdefault(item["legacy_client_id"], []).append(item)
        return [
            self._deserialize_legacy_client(r, services=services_by_client.get(r["legacy_client_id"], []))
            for r in rows
        ]

    def update_legacy_client(
        self,
        *,
        legacy_client_id: str,
        updated_at: datetime,
        client_name: str,
        contact_name: str,
        primary_phone: str,
        secondary_phone: str,
        site_location: str,
        raw_machine_type: str,
        normalized_system_type: str,
        duplicate_group_key: str,
        next_due_date: Optional[str],
        open_recommendation_text: str,
        has_open_fault: bool,
        pending_balance_kes: float,
        data_quality_flags: list[str],
        follow_up_status: Optional[str] = None,
        follow_up_outcome: Optional[str] = None,
        client_feedback: Optional[str] = None,
        next_reminder_at: Optional[datetime] = None,
        clear_next_reminder: bool = False,
        feedback_entry: Optional[dict[str, Any]] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            existing = self._conn.execute(
                "SELECT feedback_history_json, next_reminder_at FROM legacy_client_assets WHERE legacy_client_id = ?",
                (legacy_client_id,),
            ).fetchone()
            if not existing:
                return None
            history = json.loads(existing["feedback_history_json"] or "[]")
            if feedback_entry is not None:
                history.append(feedback_entry)

            resolved_rem: Optional[str]
            if clear_next_reminder:
                resolved_rem = None
            elif next_reminder_at is not None:
                resolved_rem = to_iso(next_reminder_at)
            else:
                resolved_rem = existing["next_reminder_at"]

            self._conn.execute(
                """
                UPDATE legacy_client_assets
                SET client_name = ?,
                    contact_name = ?,
                    primary_phone = ?,
                    secondary_phone = ?,
                    site_location = ?,
                    raw_machine_type = ?,
                    normalized_system_type = ?,
                    duplicate_group_key = ?,
                    next_due_date = ?,
                    open_recommendation_text = ?,
                    has_open_fault = ?,
                    pending_balance_kes = ?,
                    data_quality_flags_json = ?,
                    follow_up_status = COALESCE(?, follow_up_status),
                    follow_up_outcome = COALESCE(?, follow_up_outcome),
                    client_feedback = COALESCE(?, client_feedback),
                    next_reminder_at = ?,
                    feedback_history_json = ?,
                    updated_at = ?
                WHERE legacy_client_id = ?
                """,
                (
                    client_name,
                    contact_name,
                    primary_phone,
                    secondary_phone,
                    site_location,
                    raw_machine_type,
                    normalized_system_type,
                    duplicate_group_key,
                    next_due_date,
                    open_recommendation_text,
                    1 if has_open_fault else 0,
                    float(pending_balance_kes),
                    json.dumps(data_quality_flags),
                    follow_up_status,
                    follow_up_outcome,
                    client_feedback,
                    resolved_rem,
                    json.dumps(history),
                    to_iso(updated_at),
                    legacy_client_id,
                ),
            )
            self._conn.commit()
        return self.get_legacy_client(legacy_client_id, include_services=True)

    def link_legacy_client_job_card(
        self,
        *,
        legacy_client_id: str,
        job_card_id: str,
        job_card_no: str,
        promoted_asset_id: Optional[str],
        updated_at: datetime,
        feedback_entry: Optional[dict[str, Any]] = None,
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            existing = self._conn.execute(
                "SELECT feedback_history_json, promoted_asset_id FROM legacy_client_assets WHERE legacy_client_id = ?",
                (legacy_client_id,),
            ).fetchone()
            if not existing:
                return None
            history = json.loads(existing["feedback_history_json"] or "[]")
            if feedback_entry is not None:
                history.append(feedback_entry)
            self._conn.execute(
                """
                UPDATE legacy_client_assets
                SET follow_up_status = 'JOB_CARD_CREATED',
                    follow_up_outcome = 'SERVICE_APPROVED',
                    linked_job_card_id = ?,
                    linked_job_card_no = ?,
                    promoted_asset_id = COALESCE(?, promoted_asset_id),
                    next_reminder_at = NULL,
                    feedback_history_json = ?,
                    updated_at = ?
                WHERE legacy_client_id = ?
                """,
                (
                    job_card_id,
                    job_card_no,
                    promoted_asset_id,
                    json.dumps(history),
                    to_iso(updated_at),
                    legacy_client_id,
                ),
            )
            self._conn.commit()
        return self.get_legacy_client(legacy_client_id, include_services=True)

    def delete_legacy_client(self, legacy_client_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute(
                "DELETE FROM legacy_client_assets WHERE legacy_client_id = ?",
                (legacy_client_id,),
            )
            self._conn.commit()
            return int(cur.rowcount or 0) > 0

    def bulk_delete_legacy_clients(self, legacy_client_ids: list[str]) -> int:
        ids = [str(i).strip() for i in legacy_client_ids if str(i).strip()]
        if not ids:
            return 0
        placeholders = ",".join("?" for _ in ids)
        with self._lock:
            cur = self._conn.execute(
                f"DELETE FROM legacy_client_assets WHERE legacy_client_id IN ({placeholders})",
                ids,
            )
            self._conn.commit()
            return int(cur.rowcount or 0)

    # --- ERPNext Integration Settings, Synced Catalogs & Sync Logs ---

    def get_erpnext_settings(self) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM erpnext_integration_settings WHERE id = 1"
            ).fetchone()
            if not row:
                return None
            item = dict(row)
            for bool_col in (
                "enabled",
                "auto_push_on_events",
                "sync_items_catalog",
                "sync_customers",
                "sync_stock_entries",
                "sync_sales_invoices",
                "sync_material_requests",
                "sync_assets_and_boms",
            ):
                item[bool_col] = bool(item.get(bool_col))
            item["last_sync_summary"] = json.loads(item.pop("last_sync_summary_json") or "{}")
            return item

    def upsert_erpnext_settings(self, record: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO erpnext_integration_settings (
                    id, base_url, api_email, api_password_encrypted,
                    enabled, auto_push_on_events,
                    default_company, default_warehouse, default_price_list,
                    sync_items_catalog, sync_customers,
                    sync_stock_entries, sync_sales_invoices,
                    sync_material_requests, sync_assets_and_boms,
                    last_test_at, last_test_status, last_test_message, last_verified_user,
                    last_sync_at, last_sync_status, last_sync_summary_json,
                    updated_at, updated_by
                ) VALUES (
                    1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                )
                ON CONFLICT(id) DO UPDATE SET
                    base_url = excluded.base_url,
                    api_email = excluded.api_email,
                    api_password_encrypted = excluded.api_password_encrypted,
                    enabled = excluded.enabled,
                    auto_push_on_events = excluded.auto_push_on_events,
                    default_company = excluded.default_company,
                    default_warehouse = excluded.default_warehouse,
                    default_price_list = excluded.default_price_list,
                    sync_items_catalog = excluded.sync_items_catalog,
                    sync_customers = excluded.sync_customers,
                    sync_stock_entries = excluded.sync_stock_entries,
                    sync_sales_invoices = excluded.sync_sales_invoices,
                    sync_material_requests = excluded.sync_material_requests,
                    sync_assets_and_boms = excluded.sync_assets_and_boms,
                    last_test_at = excluded.last_test_at,
                    last_test_status = excluded.last_test_status,
                    last_test_message = excluded.last_test_message,
                    last_verified_user = excluded.last_verified_user,
                    last_sync_at = excluded.last_sync_at,
                    last_sync_status = excluded.last_sync_status,
                    last_sync_summary_json = excluded.last_sync_summary_json,
                    updated_at = excluded.updated_at,
                    updated_by = excluded.updated_by
                """,
                (
                    str(record.get("base_url") or ""),
                    str(record.get("api_email") or ""),
                    str(record.get("api_password_encrypted") or ""),
                    1 if record.get("enabled") else 0,
                    1 if record.get("auto_push_on_events", True) else 0,
                    str(record.get("default_company") or ""),
                    str(record.get("default_warehouse") or "Main Depot - PURV"),
                    str(record.get("default_price_list") or "Standard Selling"),
                    1 if record.get("sync_items_catalog", True) else 0,
                    1 if record.get("sync_customers", True) else 0,
                    1 if record.get("sync_stock_entries", True) else 0,
                    1 if record.get("sync_sales_invoices", True) else 0,
                    1 if record.get("sync_material_requests", True) else 0,
                    1 if record.get("sync_assets_and_boms", True) else 0,
                    record.get("last_test_at"),
                    str(record.get("last_test_status") or "NEVER_TESTED"),
                    str(record.get("last_test_message") or ""),
                    record.get("last_verified_user"),
                    record.get("last_sync_at"),
                    str(record.get("last_sync_status") or "NEVER_SYNCED"),
                    json.dumps(record.get("last_sync_summary") or {}),
                    str(record.get("updated_at") or ""),
                    str(record.get("updated_by") or "dashboard_admin"),
                ),
            )
            self._conn.commit()
        return self.get_erpnext_settings()  # type: ignore[return-value]

    def upsert_erpnext_synced_items(self, items: list[dict[str, Any]], synced_at: datetime) -> int:
        synced_iso = to_iso(synced_at)
        count = 0
        with self._lock:
            for item in items:
                code = str(item.get("item_code") or "").strip()
                if not code:
                    continue
                self._conn.execute(
                    """
                    INSERT INTO erpnext_synced_items (
                        item_code, item_name, item_group, uom,
                        standard_rate, valuation_rate, is_stock_item, disabled,
                        description, raw_json, synced_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(item_code) DO UPDATE SET
                        item_name = excluded.item_name,
                        item_group = excluded.item_group,
                        uom = excluded.uom,
                        standard_rate = excluded.standard_rate,
                        valuation_rate = excluded.valuation_rate,
                        is_stock_item = excluded.is_stock_item,
                        disabled = excluded.disabled,
                        description = excluded.description,
                        raw_json = excluded.raw_json,
                        synced_at = excluded.synced_at
                    """,
                    (
                        code,
                        str(item.get("item_name") or code),
                        str(item.get("item_group") or ""),
                        str(item.get("uom") or "Nos"),
                        float(item.get("standard_rate") or 0.0),
                        float(item.get("valuation_rate") or 0.0),
                        1 if item.get("is_stock_item", True) else 0,
                        1 if item.get("disabled", False) else 0,
                        str(item.get("description") or ""),
                        json.dumps(item.get("raw") or {}),
                        synced_iso,
                    ),
                )
                count += 1
            self._conn.commit()
        return count

    def list_erpnext_synced_items(
        self,
        *,
        search: Optional[str] = None,
        include_disabled: bool = False,
        limit: int = 500,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if not include_disabled:
            clauses.append("disabled = 0")
        if search and search.strip():
            q = f"%{search.strip().lower()}%"
            clauses.append("(LOWER(item_code) LIKE ? OR LOWER(item_name) LIKE ? OR LOWER(item_group) LIKE ?)")
            params.extend([q, q, q])
        where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(max(1, min(int(limit), 2000)))
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM erpnext_synced_items {where_sql} ORDER BY item_name ASC LIMIT ?",
                tuple(params),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                item = dict(row)
                item["is_stock_item"] = bool(item["is_stock_item"])
                item["disabled"] = bool(item["disabled"])
                item["raw"] = json.loads(item.pop("raw_json") or "{}")
                out.append(item)
            return out

    def count_erpnext_synced_items(self) -> int:
        with self._lock:
            row = self._conn.execute(
                "SELECT COUNT(*) AS cnt FROM erpnext_synced_items WHERE disabled = 0"
            ).fetchone()
            return int(row["cnt"] if row else 0)

    def upsert_erpnext_synced_customers(self, customers: list[dict[str, Any]], synced_at: datetime) -> int:
        synced_iso = to_iso(synced_at)
        count = 0
        with self._lock:
            for cust in customers:
                cid = str(cust.get("customer_id") or "").strip()
                if not cid:
                    continue
                self._conn.execute(
                    """
                    INSERT INTO erpnext_synced_customers (
                        customer_id, customer_name, customer_group, territory,
                        mobile_no, email_id, disabled, raw_json, synced_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(customer_id) DO UPDATE SET
                        customer_name = excluded.customer_name,
                        customer_group = excluded.customer_group,
                        territory = excluded.territory,
                        mobile_no = excluded.mobile_no,
                        email_id = excluded.email_id,
                        disabled = excluded.disabled,
                        raw_json = excluded.raw_json,
                        synced_at = excluded.synced_at
                    """,
                    (
                        cid,
                        str(cust.get("customer_name") or cid),
                        str(cust.get("customer_group") or ""),
                        str(cust.get("territory") or ""),
                        str(cust.get("mobile_no") or ""),
                        str(cust.get("email_id") or ""),
                        1 if cust.get("disabled", False) else 0,
                        json.dumps(cust.get("raw") or {}),
                        synced_iso,
                    ),
                )
                count += 1
            self._conn.commit()
        return count

    def list_erpnext_synced_customers(
        self,
        *,
        search: Optional[str] = None,
        include_disabled: bool = False,
        limit: int = 500,
    ) -> list[dict[str, Any]]:
        clauses: list[str] = []
        params: list[Any] = []
        if not include_disabled:
            clauses.append("disabled = 0")
        if search and search.strip():
            q = f"%{search.strip().lower()}%"
            clauses.append(
                "(LOWER(customer_id) LIKE ? OR LOWER(customer_name) LIKE ? OR LOWER(territory) LIKE ? OR LOWER(mobile_no) LIKE ?)"
            )
            params.extend([q, q, q, q])
        where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(max(1, min(int(limit), 2000)))
        with self._lock:
            rows = self._conn.execute(
                f"SELECT * FROM erpnext_synced_customers {where_sql} ORDER BY customer_name ASC LIMIT ?",
                tuple(params),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                item = dict(row)
                item["disabled"] = bool(item["disabled"])
                item["raw"] = json.loads(item.pop("raw_json") or "{}")
                out.append(item)
            return out

    def count_erpnext_synced_customers(self) -> int:
        with self._lock:
            row = self._conn.execute(
                "SELECT COUNT(*) AS cnt FROM erpnext_synced_customers WHERE disabled = 0"
            ).fetchone()
            return int(row["cnt"] if row else 0)

    def list_erpnext_material_requests(self, limit: int = 100) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM erpnext_material_requests ORDER BY server_created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                res = dict(row)
                res["payload"] = json.loads(res.pop("payload_json") or "{}")
                res["synced_to_erpnext"] = bool(res.get("synced_to_erpnext"))
                out.append(res)
            return out

    def mark_erpnext_stock_entry_synced(
        self,
        stock_entry_id: str,
        erpnext_doc_name: Optional[str] = None,
    ) -> None:
        with self._lock:
            self._conn.execute(
                """
                UPDATE erpnext_stock_entries
                SET synced_to_erpnext = 1,
                    erpnext_doc_name = COALESCE(?, erpnext_doc_name)
                WHERE stock_entry_id = ?
                """,
                (erpnext_doc_name, stock_entry_id),
            )
            self._conn.commit()

    def mark_erpnext_sales_invoice_synced(
        self,
        sales_invoice_id: str,
        erpnext_doc_name: Optional[str] = None,
    ) -> None:
        with self._lock:
            self._conn.execute(
                """
                UPDATE erpnext_sales_invoices
                SET synced_to_erpnext = 1,
                    erpnext_doc_name = COALESCE(?, erpnext_doc_name)
                WHERE sales_invoice_id = ?
                """,
                (erpnext_doc_name, sales_invoice_id),
            )
            self._conn.commit()

    def mark_erpnext_material_request_synced(
        self,
        material_request_id: str,
        erpnext_doc_name: Optional[str] = None,
    ) -> None:
        with self._lock:
            self._conn.execute(
                """
                UPDATE erpnext_material_requests
                SET synced_to_erpnext = 1,
                    erpnext_doc_name = COALESCE(?, erpnext_doc_name)
                WHERE material_request_id = ?
                """,
                (erpnext_doc_name, material_request_id),
            )
            self._conn.commit()

    def insert_erpnext_sync_log(self, log: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO erpnext_sync_logs (
                    log_id, action, direction, status,
                    pulled_items, pulled_customers, pushed_documents, failed_documents,
                    message, details_json, triggered_by, started_at, finished_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    str(log["log_id"]),
                    str(log["action"]),
                    str(log.get("direction") or "BIDIRECTIONAL"),
                    str(log["status"]),
                    int(log.get("pulled_items") or 0),
                    int(log.get("pulled_customers") or 0),
                    int(log.get("pushed_documents") or 0),
                    int(log.get("failed_documents") or 0),
                    str(log.get("message") or ""),
                    json.dumps(log.get("details") or {}),
                    str(log.get("triggered_by") or "dashboard_admin"),
                    str(log["started_at"]),
                    str(log["finished_at"]),
                ),
            )
            self._conn.commit()
        return log

    def list_erpnext_sync_logs(self, limit: int = 25) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM erpnext_sync_logs ORDER BY started_at DESC LIMIT ?",
                (max(1, min(int(limit), 100)),),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for row in rows:
                item = dict(row)
                item["details"] = json.loads(item.pop("details_json") or "{}")
                out.append(item)
            return out

    def save_asset_service_request_idempotent(
        self, record: dict[str, Any]
    ) -> tuple[dict[str, Any], bool]:
        with self._lock:
            existing = self._conn.execute(
                "SELECT * FROM asset_service_requests WHERE idempotency_key = ?",
                (record["idempotency_key"],),
            ).fetchone()
            if existing:
                item = dict(existing)
                item["photo_attachment_ids"] = json.loads(item.get("photo_attachment_ids") or "[]")
                return item, True

            self._conn.execute(
                """
                INSERT INTO asset_service_requests (
                    request_id, idempotency_key, asset_id, site_name,
                    requested_by_contact, requested_by_role, category, urgency,
                    description, photo_attachment_ids, status, job_card_id,
                    resolution_notes, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["request_id"],
                    record["idempotency_key"],
                    record["asset_id"],
                    record.get("site_name"),
                    record["requested_by_contact"],
                    record["requested_by_role"],
                    record["category"],
                    record.get("urgency") or "Normal",
                    record["description"],
                    json.dumps(record.get("photo_attachment_ids") or []),
                    record.get("status") or "OPEN",
                    record.get("job_card_id"),
                    record.get("resolution_notes"),
                    record["created_at"],
                    record["updated_at"],
                ),
            )
            self._conn.commit()
            out = dict(record)
            if isinstance(out.get("photo_attachment_ids"), str):
                out["photo_attachment_ids"] = json.loads(out["photo_attachment_ids"])
            return out, False

    def get_asset_service_request_by_id(
        self, request_id: str
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM asset_service_requests WHERE request_id = ?",
                (request_id,),
            ).fetchone()
            if not row:
                return None
            item = dict(row)
            item["photo_attachment_ids"] = json.loads(item.get("photo_attachment_ids") or "[]")
            return item

    def list_asset_service_requests(
        self,
        asset_id: Optional[str] = None,
        status: Optional[str] = None,
        limit: int = 50,
    ) -> list[dict[str, Any]]:
        with self._lock:
            query = "SELECT * FROM asset_service_requests WHERE 1=1"
            params: list[Any] = []
            if asset_id:
                query += " AND asset_id = ?"
                params.append(asset_id)
            if status:
                query += " AND status = ?"
                params.append(status)
            query += " ORDER BY created_at DESC LIMIT ?"
            params.append(max(1, min(int(limit), 200)))

            rows = self._conn.execute(query, params).fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                item = dict(r)
                item["photo_attachment_ids"] = json.loads(item.get("photo_attachment_ids") or "[]")
                out.append(item)
            return out

    def update_asset_service_request_status(
        self,
        request_id: str,
        status: str,
        resolution_notes: Optional[str] = None,
        job_card_id: Optional[str] = None,
    ) -> Optional[dict[str, Any]]:
        now_str = datetime.now(timezone.utc).isoformat()
        with self._lock:
            existing = self._conn.execute(
                "SELECT * FROM asset_service_requests WHERE request_id = ?",
                (request_id,),
            ).fetchone()
            if not existing:
                return None

            self._conn.execute(
                """
                UPDATE asset_service_requests
                SET status = ?,
                    resolution_notes = COALESCE(?, resolution_notes),
                    job_card_id = COALESCE(?, job_card_id),
                    updated_at = ?
                WHERE request_id = ?
                """,
                (status, resolution_notes, job_card_id, now_str, request_id),
            )
            self._conn.commit()
            return self.get_asset_service_request_by_id(request_id)

    def save_unified_additional_request_idempotent(
        self, record: dict[str, Any]
    ) -> tuple[dict[str, Any], bool]:
        with self._lock:
            existing = self._conn.execute(
                "SELECT * FROM unified_additional_requests WHERE idempotency_key = ?",
                (record["idempotency_key"],),
            ).fetchone()
            if existing:
                item = dict(existing)
                item["work_items"] = json.loads(item.pop("work_items_json") or "[]")
                item["part_items"] = json.loads(item.pop("part_items_json") or "[]")
                return item, True

            self._conn.execute(
                """
                INSERT INTO unified_additional_requests (
                    request_id, idempotency_key, job_card_id, asset_id,
                    requested_by_tech_id, reason, work_items_json, part_items_json,
                    transport_rate, evidence_photo_id, approval_status,
                    approved_by_admin_id, approved_at, rejection_reason,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    record["request_id"],
                    record["idempotency_key"],
                    record["job_card_id"],
                    record.get("asset_id"),
                    record["requested_by_tech_id"],
                    record["reason"],
                    json.dumps(record.get("work_items") or []),
                    json.dumps(record.get("part_items") or []),
                    record.get("transport_rate"),
                    record.get("evidence_photo_id"),
                    record.get("approval_status") or "PENDING_APPROVAL",
                    record.get("approved_by_admin_id"),
                    record.get("approved_at"),
                    record.get("rejection_reason"),
                    record["created_at"],
                    record["updated_at"],
                ),
            )
            self._conn.commit()
            out = dict(record)
            if isinstance(out.get("work_items"), str):
                out["work_items"] = json.loads(out["work_items"])
            if isinstance(out.get("part_items"), str):
                out["part_items"] = json.loads(out["part_items"])
            return out, False

    def get_unified_additional_request_by_id(
        self, request_id: str
    ) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM unified_additional_requests WHERE request_id = ?",
                (request_id,),
            ).fetchone()
            if not row:
                return None
            item = dict(row)
            item["work_items"] = json.loads(item.pop("work_items_json") or "[]")
            item["part_items"] = json.loads(item.pop("part_items_json") or "[]")
            return item

    def list_unified_additional_requests(
        self, job_card_id: str, status: Optional[str] = None
    ) -> list[dict[str, Any]]:
        with self._lock:
            query = "SELECT * FROM unified_additional_requests WHERE job_card_id = ?"
            params: list[Any] = [job_card_id]
            if status:
                query += " AND approval_status = ?"
                params.append(status)
            query += " ORDER BY created_at DESC"
            rows = self._conn.execute(query, params).fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                item = dict(r)
                item["work_items"] = json.loads(item.pop("work_items_json") or "[]")
                item["part_items"] = json.loads(item.pop("part_items_json") or "[]")
                out.append(item)
            return out

    def update_unified_additional_request_status(
        self,
        request_id: str,
        approval_status: str,
        approved_by_admin_id: Optional[str] = None,
        approved_at: Optional[str] = None,
        rejection_reason: Optional[str] = None,
    ) -> Optional[dict[str, Any]]:
        now_str = datetime.now(timezone.utc).isoformat()
        with self._lock:
            self._conn.execute(
                """
                UPDATE unified_additional_requests
                SET approval_status = ?,
                    approved_by_admin_id = COALESCE(?, approved_by_admin_id),
                    approved_at = COALESCE(?, approved_at),
                    rejection_reason = COALESCE(?, rejection_reason),
                    updated_at = ?
                WHERE request_id = ?
                """,
                (approval_status, approved_by_admin_id, approved_at, rejection_reason, now_str, request_id),
            )
            self._conn.commit()
            return self.get_unified_additional_request_by_id(request_id)

    # --- OTP Delivery Integrator (Email & SMS) Settings & Logs ---

    def get_otp_delivery_settings(self) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM otp_delivery_settings WHERE id = 1"
            ).fetchone()
            if not row:
                return None
            item = dict(row)
            for bool_col in (
                "sms_enabled",
                "sms_sandbox",
                "email_enabled",
                "email_smtp_use_tls",
                "allow_test_generator",
            ):
                item[bool_col] = bool(item.get(bool_col))
            item["email_smtp_port"] = int(item.get("email_smtp_port") or 587)
            raw_approved = item.get("sandbox_approved_contacts_json") or "[]"
            try:
                parsed_approved = json.loads(raw_approved)
                item["sandbox_approved_contacts"] = (
                    [str(c) for c in parsed_approved if str(c).strip()]
                    if isinstance(parsed_approved, list)
                    else []
                )
            except Exception:
                item["sandbox_approved_contacts"] = []
            return item

    def upsert_otp_delivery_settings(self, record: dict[str, Any]) -> dict[str, Any]:
        approved_list = record.get("sandbox_approved_contacts")
        if not isinstance(approved_list, list):
            try:
                approved_list = json.loads(str(record.get("sandbox_approved_contacts_json") or "[]"))
            except Exception:
                approved_list = []
        approved_json = json.dumps([str(c) for c in approved_list if str(c).strip()])
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO otp_delivery_settings (
                    id,
                    sms_enabled, sms_provider, sms_api_url, sms_username_or_sid,
                    sms_api_key_encrypted, sms_sender_id, sms_sandbox,
                    sms_last_test_at, sms_last_test_status, sms_last_test_message,
                    email_enabled, email_provider, email_api_url,
                    email_smtp_host, email_smtp_port, email_smtp_use_tls,
                    email_username, email_secret_encrypted,
                    email_from_address, email_from_name,
                    email_last_test_at, email_last_test_status, email_last_test_message,
                    allow_test_generator, sandbox_approved_contacts_json,
                    otp_template_sms, otp_template_email_subject,
                    updated_at, updated_by
                ) VALUES (
                    1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                )
                ON CONFLICT(id) DO UPDATE SET
                    sms_enabled = excluded.sms_enabled,
                    sms_provider = excluded.sms_provider,
                    sms_api_url = excluded.sms_api_url,
                    sms_username_or_sid = excluded.sms_username_or_sid,
                    sms_api_key_encrypted = excluded.sms_api_key_encrypted,
                    sms_sender_id = excluded.sms_sender_id,
                    sms_sandbox = excluded.sms_sandbox,
                    sms_last_test_at = excluded.sms_last_test_at,
                    sms_last_test_status = excluded.sms_last_test_status,
                    sms_last_test_message = excluded.sms_last_test_message,
                    email_enabled = excluded.email_enabled,
                    email_provider = excluded.email_provider,
                    email_api_url = excluded.email_api_url,
                    email_smtp_host = excluded.email_smtp_host,
                    email_smtp_port = excluded.email_smtp_port,
                    email_smtp_use_tls = excluded.email_smtp_use_tls,
                    email_username = excluded.email_username,
                    email_secret_encrypted = excluded.email_secret_encrypted,
                    email_from_address = excluded.email_from_address,
                    email_from_name = excluded.email_from_name,
                    email_last_test_at = excluded.email_last_test_at,
                    email_last_test_status = excluded.email_last_test_status,
                    email_last_test_message = excluded.email_last_test_message,
                    allow_test_generator = excluded.allow_test_generator,
                    sandbox_approved_contacts_json = excluded.sandbox_approved_contacts_json,
                    otp_template_sms = excluded.otp_template_sms,
                    otp_template_email_subject = excluded.otp_template_email_subject,
                    updated_at = excluded.updated_at,
                    updated_by = excluded.updated_by
                """,
                (
                    1 if record.get("sms_enabled") else 0,
                    str(record.get("sms_provider") or "africas_talking"),
                    str(record.get("sms_api_url") or ""),
                    str(record.get("sms_username_or_sid") or ""),
                    str(record.get("sms_api_key_encrypted") or ""),
                    str(record.get("sms_sender_id") or "PURVEYOR"),
                    1 if record.get("sms_sandbox") else 0,
                    record.get("sms_last_test_at"),
                    str(record.get("sms_last_test_status") or "NEVER_TESTED"),
                    str(record.get("sms_last_test_message") or ""),
                    1 if record.get("email_enabled") else 0,
                    str(record.get("email_provider") or "smtp"),
                    str(record.get("email_api_url") or ""),
                    str(record.get("email_smtp_host") or ""),
                    int(record.get("email_smtp_port") or 587),
                    1 if record.get("email_smtp_use_tls", True) else 0,
                    str(record.get("email_username") or ""),
                    str(record.get("email_secret_encrypted") or ""),
                    str(record.get("email_from_address") or ""),
                    str(record.get("email_from_name") or "Purveyor Operations"),
                    record.get("email_last_test_at"),
                    str(record.get("email_last_test_status") or "NEVER_TESTED"),
                    str(record.get("email_last_test_message") or ""),
                    1 if record.get("allow_test_generator", True) else 0,
                    approved_json,
                    str(
                        record.get("otp_template_sms")
                        or "Purveyor verification code for {asset_id}: {otp}. Valid for {ttl_minutes} min. Do not share."
                    ),
                    str(
                        record.get("otp_template_email_subject")
                        or "Purveyor Operator Login Code ({asset_id})"
                    ),
                    str(record.get("updated_at") or ""),
                    str(record.get("updated_by") or "dashboard_admin"),
                ),
            )
            self._conn.commit()
        return self.get_otp_delivery_settings()  # type: ignore[return-value]

    def append_otp_delivery_log(self, log: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO otp_delivery_logs (
                    log_id, channel, provider, recipient_masked, asset_id, challenge_id,
                    purpose, status, provider_message_id, latency_ms, message, triggered_by, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    str(log["log_id"]),
                    str(log["channel"]),
                    str(log["provider"]),
                    str(log["recipient_masked"]),
                    log.get("asset_id"),
                    log.get("challenge_id"),
                    str(log.get("purpose") or "OPERATOR_LOGIN"),
                    str(log["status"]),
                    log.get("provider_message_id"),
                    int(log.get("latency_ms") or 0),
                    str(log.get("message") or ""),
                    str(log.get("triggered_by") or "system"),
                    str(log["created_at"]),
                ),
            )
            self._conn.commit()
        return log

    def list_otp_delivery_logs(self, limit: int = 25) -> list[dict[str, Any]]:
        safe_limit = max(1, min(int(limit or 25), 200))
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM otp_delivery_logs ORDER BY created_at DESC LIMIT ?",
                (safe_limit,),
            ).fetchall()
            return [dict(r) for r in rows]

    def get_otp_delivery_stats(self, since: datetime) -> dict[str, int]:
        since_iso = to_iso(since)
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT channel, status, COUNT(*) AS cnt
                FROM otp_delivery_logs
                WHERE created_at >= ?
                GROUP BY channel, status
                """,
                (since_iso,),
            ).fetchall()
            stats = {
                "sent_24h": 0,
                "failed_24h": 0,
                "generated_test_24h": 0,
                "sms_sent_24h": 0,
                "email_sent_24h": 0,
                "sandbox_direct_24h": 0,
            }
            for r in rows:
                cnt = int(r["cnt"])
                st = str(r["status"])
                ch = str(r["channel"])
                if st == "SENT":
                    stats["sent_24h"] += cnt
                    if ch == "sms":
                        stats["sms_sent_24h"] += cnt
                    elif ch == "email":
                        stats["email_sent_24h"] += cnt
                elif st == "FAILED":
                    stats["failed_24h"] += cnt
                elif st == "SANDBOX_DIRECT":
                    stats["generated_test_24h"] += cnt
                    stats["sandbox_direct_24h"] += cnt
                elif st == "GENERATED_ONLY":
                    stats["generated_test_24h"] += cnt
            return stats

    # --- RO 1000 LPH Plant Health, Shift Readings, PM-01..18 & Major Service History ---

    def get_ro_plant_health_state(self, asset_id: str) -> Optional[dict[str, Any]]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM ro_plant_health_state WHERE asset_id = ?",
                (asset_id,),
            ).fetchone()
            if row is None:
                return None
            item = dict(row)
            item["is_simulated_baseline"] = bool(item.get("is_simulated_baseline"))
            return item

    def list_ro_plant_health_states(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM ro_plant_health_state ORDER BY updated_at DESC, asset_id ASC"
            ).fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                item = dict(r)
                item["is_simulated_baseline"] = bool(item.get("is_simulated_baseline"))
                out.append(item)
            return out

    def upsert_ro_plant_health_state(self, state: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO ro_plant_health_state (
                    asset_id, site_name, rated_capacity_lph, latest_product_lph,
                    cartridge_delta_p_bar, multimedia_delta_p_bar, membrane_rejection_pct,
                    normalized_flow_decline_pct, carbon_remaining_days, chlorine_mg_l,
                    resin_remaining_days, hardness_mg_l, antiscalant_liters,
                    antiscalant_tank_capacity_liters, antiscalant_daily_usage_liters,
                    regeneration_salt_kg, regeneration_salt_capacity_kg,
                    regeneration_salt_daily_usage_kg, uv_lamp_hours_used,
                    uv_lamp_rated_hours, is_simulated_baseline, updated_at, updated_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(asset_id) DO UPDATE SET
                    site_name = excluded.site_name,
                    rated_capacity_lph = excluded.rated_capacity_lph,
                    latest_product_lph = excluded.latest_product_lph,
                    cartridge_delta_p_bar = excluded.cartridge_delta_p_bar,
                    multimedia_delta_p_bar = excluded.multimedia_delta_p_bar,
                    membrane_rejection_pct = excluded.membrane_rejection_pct,
                    normalized_flow_decline_pct = excluded.normalized_flow_decline_pct,
                    carbon_remaining_days = excluded.carbon_remaining_days,
                    chlorine_mg_l = excluded.chlorine_mg_l,
                    resin_remaining_days = excluded.resin_remaining_days,
                    hardness_mg_l = excluded.hardness_mg_l,
                    antiscalant_liters = excluded.antiscalant_liters,
                    antiscalant_tank_capacity_liters = excluded.antiscalant_tank_capacity_liters,
                    antiscalant_daily_usage_liters = excluded.antiscalant_daily_usage_liters,
                    regeneration_salt_kg = excluded.regeneration_salt_kg,
                    regeneration_salt_capacity_kg = excluded.regeneration_salt_capacity_kg,
                    regeneration_salt_daily_usage_kg = excluded.regeneration_salt_daily_usage_kg,
                    uv_lamp_hours_used = excluded.uv_lamp_hours_used,
                    uv_lamp_rated_hours = excluded.uv_lamp_rated_hours,
                    is_simulated_baseline = excluded.is_simulated_baseline,
                    updated_at = excluded.updated_at,
                    updated_by = excluded.updated_by
                """,
                (
                    str(state["asset_id"]),
                    str(state.get("site_name") or "Demo plant"),
                    float(state.get("rated_capacity_lph", 1000.0)),
                    float(state.get("latest_product_lph", 985.0)),
                    float(state.get("cartridge_delta_p_bar", 0.85)),
                    float(state.get("multimedia_delta_p_bar", 0.25)),
                    float(state.get("membrane_rejection_pct", 98.0)),
                    float(state.get("normalized_flow_decline_pct", 4.0)),
                    int(state.get("carbon_remaining_days", 21)),
                    None if state.get("chlorine_mg_l") is None else float(state["chlorine_mg_l"]),
                    int(state.get("resin_remaining_days", 150)),
                    float(state.get("hardness_mg_l", 2.0)),
                    float(state.get("antiscalant_liters", 12.0)),
                    float(state.get("antiscalant_tank_capacity_liters", 50.0)),
                    float(state.get("antiscalant_daily_usage_liters", 2.0)),
                    float(state.get("regeneration_salt_kg", 15.0)),
                    float(state.get("regeneration_salt_capacity_kg", 125.0)),
                    float(state.get("regeneration_salt_daily_usage_kg", 5.0)),
                    float(state.get("uv_lamp_hours_used", 3240.0)),
                    float(state.get("uv_lamp_rated_hours", 9000.0)),
                    1 if state.get("is_simulated_baseline") else 0,
                    str(state["updated_at"]),
                    str(state.get("updated_by") or "system"),
                ),
            )
            self._conn.commit()
        return self.get_ro_plant_health_state(str(state["asset_id"])) or state

    def _hydrate_ro_shift_row(self, row: sqlite3.Row) -> dict[str, Any]:
        item = dict(row)
        item["leaks_detected"] = bool(item.get("leaks_detected"))
        raw_warnings = item.pop("validation_warnings_json", "[]")
        try:
            item["validation_warnings"] = json.loads(raw_warnings) if raw_warnings else []
        except Exception:
            item["validation_warnings"] = []
        return item

    def get_ro_shift_reading_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        if not idempotency_key:
            return None
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM ro_shift_readings WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return self._hydrate_ro_shift_row(row) if row is not None else None

    def list_ro_shift_readings(self, asset_id: str, limit: int = 100) -> list[dict[str, Any]]:
        safe_limit = max(1, min(int(limit or 100), 500))
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM ro_shift_readings
                WHERE asset_id = ?
                ORDER BY date_iso DESC,
                         CASE WHEN shift_code = 'PM' THEN 1 ELSE 0 END DESC,
                         recorded_at DESC
                LIMIT ?
                """,
                (asset_id, safe_limit),
            ).fetchall()
            return [self._hydrate_ro_shift_row(r) for r in rows]

    def upsert_ro_shift_reading(self, rec: dict[str, Any]) -> dict[str, Any]:
        warnings = rec.get("validation_warnings") or []
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO ro_shift_readings (
                    reading_id, idempotency_key, asset_id, date_iso, shift_code,
                    filter_inlet_bar, filter_outlet_bar, ro_inlet_bar, ro_reject_bar,
                    product_lph, reject_lph, feed_conductivity_us_cm, product_conductivity_us_cm,
                    temp_c, chemical_pct, hardness_mg_l, chlorine_mg_l, leaks_detected,
                    operator_name, filter_delta_p_bar, ro_delta_p_bar, recovery_pct,
                    rejection_pct, normalized_flow_decline_pct, validation_warnings_json,
                    recorded_at, synced_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(reading_id) DO UPDATE SET
                    filter_inlet_bar = excluded.filter_inlet_bar,
                    filter_outlet_bar = excluded.filter_outlet_bar,
                    ro_inlet_bar = excluded.ro_inlet_bar,
                    ro_reject_bar = excluded.ro_reject_bar,
                    product_lph = excluded.product_lph,
                    reject_lph = excluded.reject_lph,
                    feed_conductivity_us_cm = excluded.feed_conductivity_us_cm,
                    product_conductivity_us_cm = excluded.product_conductivity_us_cm,
                    temp_c = excluded.temp_c,
                    chemical_pct = excluded.chemical_pct,
                    hardness_mg_l = excluded.hardness_mg_l,
                    chlorine_mg_l = excluded.chlorine_mg_l,
                    leaks_detected = excluded.leaks_detected,
                    operator_name = excluded.operator_name,
                    filter_delta_p_bar = excluded.filter_delta_p_bar,
                    ro_delta_p_bar = excluded.ro_delta_p_bar,
                    recovery_pct = excluded.recovery_pct,
                    rejection_pct = excluded.rejection_pct,
                    normalized_flow_decline_pct = excluded.normalized_flow_decline_pct,
                    validation_warnings_json = excluded.validation_warnings_json,
                    recorded_at = excluded.recorded_at,
                    synced_at = excluded.synced_at
                """,
                (
                    str(rec["reading_id"]),
                    rec.get("idempotency_key"),
                    str(rec["asset_id"]),
                    str(rec["date_iso"]),
                    str(rec["shift_code"]),
                    float(rec["filter_inlet_bar"]),
                    float(rec["filter_outlet_bar"]),
                    float(rec["ro_inlet_bar"]),
                    float(rec["ro_reject_bar"]),
                    float(rec["product_lph"]),
                    float(rec["reject_lph"]),
                    float(rec["feed_conductivity_us_cm"]),
                    float(rec["product_conductivity_us_cm"]),
                    float(rec["temp_c"]),
                    float(rec["chemical_pct"]),
                    float(rec["hardness_mg_l"]),
                    None if rec.get("chlorine_mg_l") is None else float(rec["chlorine_mg_l"]),
                    1 if rec.get("leaks_detected") else 0,
                    str(rec.get("operator_name") or "Operator"),
                    float(rec["filter_delta_p_bar"]),
                    float(rec["ro_delta_p_bar"]),
                    float(rec["recovery_pct"]),
                    float(rec["rejection_pct"]),
                    float(rec["normalized_flow_decline_pct"]),
                    json.dumps(list(warnings)),
                    str(rec["recorded_at"]),
                    str(rec["synced_at"]),
                ),
            )
            self._conn.commit()
        return rec

    def list_ro_pm_tasks(self, asset_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM ro_pm_tasks WHERE asset_id = ? ORDER BY code ASC",
                (asset_id,),
            ).fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                item = dict(r)
                item["condition_review_required"] = bool(item.get("condition_review_required"))
                out.append(item)
            return out

    def upsert_ro_pm_task(self, task: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO ro_pm_tasks (
                    task_key, asset_id, code, activity, frequency, interval_days,
                    responsible, last_completed_date_iso, next_due_date_iso,
                    observation, action_basis, condition_review_required,
                    updated_at, updated_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(task_key) DO UPDATE SET
                    activity = excluded.activity,
                    frequency = excluded.frequency,
                    interval_days = excluded.interval_days,
                    responsible = excluded.responsible,
                    last_completed_date_iso = excluded.last_completed_date_iso,
                    next_due_date_iso = excluded.next_due_date_iso,
                    observation = excluded.observation,
                    action_basis = excluded.action_basis,
                    condition_review_required = excluded.condition_review_required,
                    updated_at = excluded.updated_at,
                    updated_by = excluded.updated_by
                """,
                (
                    str(task["task_key"]),
                    str(task["asset_id"]),
                    str(task["code"]),
                    str(task["activity"]),
                    str(task["frequency"]),
                    None if task.get("interval_days") is None else int(task["interval_days"]),
                    str(task["responsible"]),
                    task.get("last_completed_date_iso"),
                    task.get("next_due_date_iso"),
                    str(task.get("observation") or ""),
                    str(task.get("action_basis") or ""),
                    1 if task.get("condition_review_required") else 0,
                    str(task["updated_at"]),
                    str(task.get("updated_by") or "system"),
                ),
            )
            self._conn.commit()
        return task

    def upsert_ro_pm_tasks(self, tasks: list[dict[str, Any]]) -> None:
        for task in tasks:
            self.upsert_ro_pm_task(task)

    def get_ro_major_service_by_idempotency_key(self, idempotency_key: str) -> Optional[dict[str, Any]]:
        if not idempotency_key:
            return None
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM ro_major_service_history WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return dict(row) if row is not None else None

    def list_ro_major_service_history(self, asset_id: str) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM ro_major_service_history
                WHERE asset_id = ?
                ORDER BY CASE WHEN status = 'ASSESSMENT_PENDING' THEN 0 ELSE 1 END ASC,
                         date_iso DESC,
                         updated_at DESC
                """,
                (asset_id,),
            ).fetchall()
            return [dict(r) for r in rows]

    def upsert_ro_major_service_record(self, rec: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO ro_major_service_history (
                    service_id, idempotency_key, asset_id, date_iso, service_type,
                    status, trigger_reason, before_metric, after_metric, parts_materials,
                    technician_name, verification_notes, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(service_id) DO UPDATE SET
                    date_iso = excluded.date_iso,
                    service_type = excluded.service_type,
                    status = excluded.status,
                    trigger_reason = excluded.trigger_reason,
                    before_metric = excluded.before_metric,
                    after_metric = excluded.after_metric,
                    parts_materials = excluded.parts_materials,
                    technician_name = excluded.technician_name,
                    verification_notes = excluded.verification_notes,
                    updated_at = excluded.updated_at
                """,
                (
                    str(rec["service_id"]),
                    rec.get("idempotency_key"),
                    str(rec["asset_id"]),
                    str(rec["date_iso"]),
                    str(rec["service_type"]),
                    str(rec["status"]),
                    str(rec["trigger_reason"]),
                    str(rec.get("before_metric") or ""),
                    str(rec.get("after_metric") or ""),
                    str(rec.get("parts_materials") or ""),
                    str(rec.get("technician_name") or "Technician"),
                    str(rec.get("verification_notes") or ""),
                    str(rec["created_at"]),
                    str(rec["updated_at"]),
                ),
            )
            self._conn.commit()
        return rec


