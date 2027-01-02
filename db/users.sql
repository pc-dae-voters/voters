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
    real_person BOOLEAN NOT NULL DEFAULT FALSE,
    created TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE users IS 'Users of the API, citizens aged 18 or over and administrators.';
COMMENT ON COLUMN users.username IS 'The name the user signs in with, a citizen''s id for citizens.';
COMMENT ON COLUMN users.citizen_id IS 'The user''s citizen, NULL for administrators who are not citizens.';
COMMENT ON COLUMN users.password IS 'A bcrypt hash of the user''s password.';
COMMENT ON COLUMN users.context IS 'The user''s roles in each scope, e.g. {"scopes": {"voters": {"national": "READ", "constituencies": [{"id": 12, "role": "ADMIN"}]}}}, empty for citizens.';
COMMENT ON COLUMN users.real_person IS 'A real person, a test person load-test-people.py adds, whose password the API keeps the same as the administrator''s when VOTERS_ADMIN_PASSWORD is set.';
COMMENT ON COLUMN users.token_version IS 'Tokens with an older version are rejected, incremented when the user signs out everywhere or changes their password.';

-- sync_citizen_users, which adds and removes the citizens' users, is in extras.sql, so it can be updated on a loaded
-- database
