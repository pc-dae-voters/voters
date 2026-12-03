-- Drop the table if it exists
DROP TABLE IF EXISTS auth_keys CASCADE;

-- The keys the API signs its tokens with, so every replica uses the same key and tokens survive restarts. The API
-- adds one when the table is empty, and signs with the newest, so adding a key invalidates every token. Not used if
-- the API's VOTERS_JWT_SECRET is set
CREATE TABLE IF NOT EXISTS auth_keys (
    id SERIAL PRIMARY KEY,
    secret BYTEA NOT NULL,
    created TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE auth_keys IS 'HMAC keys the API signs its tokens with, the newest is used.';
