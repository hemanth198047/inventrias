-- Two-step sign-in (TOTP). The secret is stored encrypted (AES-GCM) with a key that lives in the server environment, never in the database.
CREATE TABLE user_mfa (
    user_id     uuid PRIMARY KEY REFERENCES app_user(id),
    secret_enc  bytea NOT NULL,
    enabled     boolean NOT NULL DEFAULT false,
    last_step   bigint NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    enabled_at  timestamptz
);
CREATE TABLE mfa_recovery_code (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid NOT NULL REFERENCES app_user(id),
    code_hash   text NOT NULL,
    used_at     timestamptz,
    UNIQUE (user_id, code_hash)
);
