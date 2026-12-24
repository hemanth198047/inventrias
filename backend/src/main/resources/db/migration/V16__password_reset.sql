-- Self-service password reset by email. Only a hash of the token is stored; the token itself exists only in the email.
CREATE TABLE password_reset_token (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid        NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    token_hash  text        NOT NULL UNIQUE,
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_reset_user ON password_reset_token(user_id, created_at DESC);
