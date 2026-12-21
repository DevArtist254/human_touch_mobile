-- 016: Sandbox Direct App OTP Channel (no SMS/Email required for admin-approved contacts)

ALTER TABLE otp_delivery_settings
    ADD COLUMN IF NOT EXISTS sandbox_approved_contacts_json TEXT NOT NULL DEFAULT '[]';

ALTER TABLE qr_otp_challenges
    ADD COLUMN IF NOT EXISTS sandbox_id TEXT NULL;

ALTER TABLE qr_otp_challenges
    DROP CONSTRAINT IF EXISTS qr_otp_challenges_channel_check;

ALTER TABLE qr_otp_challenges
    ADD CONSTRAINT qr_otp_challenges_channel_check
    CHECK (channel IN ('sms', 'email', 'magic_link', 'sandbox_app'));

CREATE TABLE IF NOT EXISTS sandbox_otp_codes (
    sandbox_id          TEXT PRIMARY KEY,
    contact_normalized  TEXT NOT NULL,
    contact_display     TEXT NOT NULL DEFAULT '',
    asset_id            TEXT NULL,
    otp_hash            TEXT NOT NULL,
    is_consumed         BOOLEAN NOT NULL DEFAULT FALSE,
    expires_at          TIMESTAMPTZ NOT NULL,
    created_by          TEXT NOT NULL DEFAULT 'dashboard_admin',
    created_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sandbox_otp_contact_active
    ON sandbox_otp_codes (contact_normalized, is_consumed, expires_at DESC);
