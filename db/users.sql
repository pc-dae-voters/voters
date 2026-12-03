-- crypt and gen_salt, used by sync_citizen_users to hash the citizens' initial passwords
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- Drop the table if it exists
DROP TABLE IF EXISTS users CASCADE;

-- The API's users, see docs/spec/access-control.md. Every living citizen aged 18 or over is a user, whose username is
-- their citizen id, added by sync_citizen_users, administrators may have no citizen. The password is a bcrypt hash
CREATE TABLE IF NOT EXISTS users (
    id SERIAL PRIMARY KEY,
    username VARCHAR(64) UNIQUE NOT NULL,
    citizen_id INTEGER UNIQUE REFERENCES citizen(id) ON DELETE CASCADE,
    password VARCHAR(100) NOT NULL,
    context JSONB NOT NULL DEFAULT '{}',
    token_version INTEGER NOT NULL DEFAULT 0,
    created TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE users IS 'Users of the API, citizens aged 18 or over and administrators.';
COMMENT ON COLUMN users.username IS 'The name the user signs in with, a citizen''s id for citizens.';
COMMENT ON COLUMN users.citizen_id IS 'The user''s citizen, NULL for administrators who are not citizens.';
COMMENT ON COLUMN users.password IS 'A bcrypt hash of the user''s password.';
COMMENT ON COLUMN users.context IS 'The user''s roles in each scope, e.g. {"scopes": {"voters": {"national": "READ", "constituencies": [{"id": 12, "role": "ADMIN"}]}}}, empty for citizens.';
COMMENT ON COLUMN users.token_version IS 'Tokens with an older version are rejected, incremented when the user signs out everywhere or changes their password.';

-- Adds a user for each living citizen aged 18 or over who doesn't have one, with the password password-<citizen id>,
-- and removes the users of citizens who have died or are under 18. Citizens without a birth record are not added, as
-- their age is unknown. only_citizen limits it to one citizen. rounds is the bcrypt cost, the API rehashes a password
-- with its own cost when the user signs in, so a low cost keeps loading large populations quick
CREATE OR REPLACE FUNCTION sync_citizen_users(rounds INTEGER DEFAULT 4, only_citizen INTEGER DEFAULT NULL)
RETURNS TABLE (added BIGINT, removed BIGINT) AS $$
DECLARE
    n_added BIGINT;
    n_removed BIGINT;
BEGIN
    DELETE FROM users u USING citizen c
    WHERE u.citizen_id = c.id
      AND (only_citizen IS NULL OR c.id = only_citizen)
      AND (c.died IS NOT NULL
           OR EXISTS (SELECT 1 FROM births b WHERE b.citizen_id = c.id AND b.date > current_date - INTERVAL '18 years'));
    GET DIAGNOSTICS n_removed = ROW_COUNT;

    INSERT INTO users (username, citizen_id, password)
    SELECT c.id::text, c.id, crypt('password-' || c.id, gen_salt('bf', rounds))
    FROM citizen c
    WHERE c.died IS NULL
      AND (only_citizen IS NULL OR c.id = only_citizen)
      AND EXISTS (SELECT 1 FROM births b WHERE b.citizen_id = c.id AND b.date <= current_date - INTERVAL '18 years')
      AND NOT EXISTS (SELECT 1 FROM births b WHERE b.citizen_id = c.id AND b.date > current_date - INTERVAL '18 years')
      AND NOT EXISTS (SELECT 1 FROM users u WHERE u.citizen_id = c.id)
    ON CONFLICT DO NOTHING;
    GET DIAGNOSTICS n_added = ROW_COUNT;

    RETURN QUERY SELECT n_added, n_removed;
END;
$$ LANGUAGE plpgsql;
