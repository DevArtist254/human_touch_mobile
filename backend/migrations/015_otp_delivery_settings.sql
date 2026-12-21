-- 015: OTP Delivery Integrator Settings (SMS & Email) and Delivery Audit Logs

CREATE TABLE IF NOT EXISTS otp_delivery_settings (
    id                          INTEGER PRIMARY KEY CHECK (id = 1),
    sms_enabled                 BOOLEAN NOT NULL DEFAULT FALSE,
    sms_provider                TEXT NOT NULL DEFAULT 'africas_talking',
    sms_api_url                 TEXT NOT NULL DEFAULT '',
    sms_username_or_sid         TEXT NOT NULL DEFAULT '',
    sms_api_key_encrypted       TEXT NOT NULL DEFAULT '',
    sms_sender_id               TEXT NOT NULL DEFAULT 'PURVEYOR',
    sms_sandbox                 BOOLEAN NOT NULL DEFAULT FALSE,
    sms_last_test_at            TIMESTAMPTZ NULL,
    sms_last_test_status        TEXT NOT NULL DEFAULT 'NEVER_TESTED',
    sms_last_test_message       TEXT NOT NULL DEFAULT '',
    email_enabled               BOOLEAN NOT NULL DEFAULT FALSE,
    email_provider              TEXT NOT NULL DEFAULT 'smtp',
    email_api_url               TEXT NOT NULL DEFAULT '',
    email_smtp_host             TEXT NOT NULL DEFAULT '',
    email_smtp_port             INTEGER NOT NULL DEFAULT 587,
    email_smtp_use_tls          BOOLEAN NOT NULL DEFAULT TRUE,
    email_username              TEXT NOT NULL DEFAULT '',
    email_secret_encrypted      TEXT NOT NULL DEFAULT '',
    email_from_address          TEXT NOT NULL DEFAULT '',
    email_from_name             TEXT NOT NULL DEFAULT 'Purveyor Operations',
    email_last_test_at          TIMESTAMPTZ NULL,
    email_last_test_status      TEXT NOT NULL DEFAULT 'NEVER_TESTED',
    email_last_test_message     TEXT NOT NULL DEFAULT '',
    allow_test_generator        BOOLEAN NOT NULL DEFAULT TRUE,
    otp_template_sms            TEXT NOT NULL DEFAULT 'Purveyor verification code for {asset_id}: {otp}. Valid for {ttl_minutes} min. Do not share.',
    otp_template_email_subject  TEXT NOT NULL DEFAULT 'Purveyor Operator Login Code ({asset_id})',
    updated_at                  TIMESTAMPTZ NULL,
    updated_by                  TEXT NOT NULL DEFAULT 'dashboard_admin'
);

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
    created_at                  TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_otp_delivery_logs_time
    ON otp_delivery_logs (created_at DESC);
