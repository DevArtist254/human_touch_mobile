-- 014: Operator QR Login Hardening (session-to-QR binding, absolute TTL, OTP rate-limit index)

ALTER TABLE auth_sessions
    ADD COLUMN IF NOT EXISTS qr_token_id TEXT NULL;

ALTER TABLE auth_sessions
    ADD COLUMN IF NOT EXISTS absolute_expires_at TIMESTAMPTZ NULL;

CREATE INDEX IF NOT EXISTS idx_auth_sessions_qr_token
    ON auth_sessions (qr_token_id);

CREATE INDEX IF NOT EXISTS idx_qr_otp_challenges_lookup
    ON qr_otp_challenges (qr_token_id, contact, server_created_at DESC);
