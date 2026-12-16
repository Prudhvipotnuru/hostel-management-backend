CREATE TABLE owner_refresh_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id UUID NOT NULL REFERENCES owners(id),
    token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX owner_refresh_tokens_owner_idx ON owner_refresh_tokens(owner_id);
CREATE INDEX owner_refresh_tokens_expiry_idx ON owner_refresh_tokens(expires_at);
CREATE UNIQUE INDEX residents_phone_number_global_unique ON residents(phone_number);

