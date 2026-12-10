-- Purveyor Migration 006: Job Image Sharing (JobAttachment) & Inventory Manager Product Requests + ERPNext Material Request

CREATE TABLE IF NOT EXISTS job_attachments (
    attachment_id         VARCHAR(64) PRIMARY KEY,
    idempotency_key       VARCHAR(128) NOT NULL UNIQUE,
    asset_id              VARCHAR(64) NOT NULL,
    job_card_id           VARCHAR(64) NULL REFERENCES job_cards(id),
    chat_message_id       VARCHAR(64) NULL REFERENCES chat_messages(message_id),
    uploaded_by_id        VARCHAR(128) NOT NULL,
    uploaded_by_role      VARCHAR(32) NOT NULL CHECK (
        uploaded_by_role IN ('Technician', 'Operator', 'Client_Signer', 'Admin', 'Inventory_Manager')
    ),
    photo_tag             VARCHAR(32) NOT NULL DEFAULT 'General' CHECK (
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
    sha256_hash           VARCHAR(64) NULL,
    visibility            VARCHAR(32) NOT NULL DEFAULT 'Shared_Asset_Thread' CHECK (
        visibility IN ('Shared_Asset_Thread', 'Internal_Ops_Only')
    ),
    captured_at_device    TIMESTAMPTZ NOT NULL,
    monotonic_elapsed_ms  BIGINT NOT NULL DEFAULT 0,
    server_received_at    TIMESTAMPTZ NOT NULL,
    upload_status         VARCHAR(24) NOT NULL DEFAULT 'Synced' CHECK (
        upload_status IN ('Queued', 'Uploading', 'Synced', 'Failed')
    )
);

CREATE INDEX IF NOT EXISTS idx_job_attachments_asset_time
    ON job_attachments (asset_id, captured_at_device DESC);

CREATE INDEX IF NOT EXISTS idx_job_attachments_job_card
    ON job_attachments (job_card_id, captured_at_device ASC);

CREATE TABLE IF NOT EXISTS inventory_part_requests (
    request_id                        VARCHAR(64) PRIMARY KEY,
    idempotency_key                   VARCHAR(128) NOT NULL UNIQUE,
    job_card_id                       VARCHAR(64) NOT NULL,
    asset_id                          VARCHAR(64) NOT NULL,
    chat_message_id                   VARCHAR(64) NULL REFERENCES chat_messages(message_id),
    requested_by_tech_id              VARCHAR(128) NOT NULL,
    requested_by_name                 VARCHAR(160) NOT NULL,
    urgency                           VARCHAR(32) NOT NULL DEFAULT 'Immediate_On_Site' CHECK (
        urgency IN ('Immediate_On_Site', 'Next_Visit', 'Scheduled_Replacement')
    ),
    fulfillment_mode                  VARCHAR(32) NOT NULL DEFAULT 'Tech_Pickup' CHECK (
        fulfillment_mode IN ('Tech_Pickup', 'Site_Dispatch')
    ),
    notes                             TEXT NOT NULL DEFAULT '',
    reference_photo_ids_json          JSONB NOT NULL DEFAULT '[]'::jsonb,
    status                            VARCHAR(40) NOT NULL DEFAULT 'Pending_Inventory_Approval' CHECK (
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
    reviewed_by_inventory_manager_id  VARCHAR(128) NULL,
    reviewed_at                       TIMESTAMPTZ NULL,
    review_notes                      TEXT NOT NULL DEFAULT '',
    erpnext_material_request_id       VARCHAR(64) NULL,
    erpnext_stock_entry_id            VARCHAR(64) NULL,
    created_at_device                 TIMESTAMPTZ NOT NULL,
    server_received_at                TIMESTAMPTZ NOT NULL,
    updated_at                        TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_inventory_requests_status_time
    ON inventory_part_requests (status, server_received_at DESC);

CREATE INDEX IF NOT EXISTS idx_inventory_requests_job_card
    ON inventory_part_requests (job_card_id, server_received_at DESC);

CREATE TABLE IF NOT EXISTS inventory_request_lines (
    line_id                 VARCHAR(64) PRIMARY KEY,
    request_id              VARCHAR(64) NOT NULL REFERENCES inventory_part_requests(request_id) ON DELETE CASCADE,
    erpnext_item_code       VARCHAR(64) NULL,
    item_name               VARCHAR(200) NOT NULL,
    requested_qty           DOUBLE PRECISION NOT NULL CHECK (requested_qty > 0),
    approved_qty            DOUBLE PRECISION NULL CHECK (approved_qty IS NULL OR approved_qty >= 0),
    uom                     VARCHAR(32) NOT NULL DEFAULT 'Nos',
    warehouse               VARCHAR(128) NULL,
    unit_rate_hint          DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    is_custom_unlisted_item BOOLEAN NOT NULL DEFAULT FALSE,
    coverage_hint           VARCHAR(24) NOT NULL DEFAULT 'Billable' CHECK (
        coverage_hint IN ('Billable', 'Warranty', 'AMC', 'Goodwill')
    ),
    substituted_item_code   VARCHAR(64) NULL,
    substitution_note       TEXT NOT NULL DEFAULT ''
);

CREATE INDEX IF NOT EXISTS idx_inventory_lines_request
    ON inventory_request_lines (request_id);

CREATE TABLE IF NOT EXISTS erpnext_material_requests (
    material_request_id     VARCHAR(64) PRIMARY KEY,
    request_id              VARCHAR(64) NOT NULL UNIQUE REFERENCES inventory_part_requests(request_id),
    job_card_id             VARCHAR(64) NOT NULL,
    asset_id                VARCHAR(64) NOT NULL,
    material_request_type   VARCHAR(32) NOT NULL CHECK (
        material_request_type IN ('Material Issue', 'Material Transfer')
    ),
    set_warehouse           VARCHAR(128) NOT NULL DEFAULT 'Main Depot - PURV',
    docstatus               INTEGER NOT NULL DEFAULT 1,
    payload_json            JSONB NOT NULL DEFAULT '{}'::jsonb,
    server_created_at       TIMESTAMPTZ NOT NULL
);

CREATE TABLE IF NOT EXISTS inventory_manager_notifications (
    notification_id         VARCHAR(64) PRIMARY KEY,
    request_id              VARCHAR(64) NOT NULL REFERENCES inventory_part_requests(request_id),
    asset_id                VARCHAR(64) NOT NULL,
    job_card_id             VARCHAR(64) NOT NULL,
    recipient_role          VARCHAR(32) NOT NULL DEFAULT 'Inventory_Manager',
    title                   VARCHAR(200) NOT NULL,
    summary                 TEXT NOT NULL,
    status                  VARCHAR(24) NOT NULL DEFAULT 'UNREAD',
    created_at              TIMESTAMPTZ NOT NULL
);
