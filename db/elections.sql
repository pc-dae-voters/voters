-- Drop the table if it exists
DROP TABLE IF EXISTS elections CASCADE;

-- Parliamentary elections, a general election, NATIONAL, or a BY_ELECTION in one constituency, see
-- docs/spec/elections.md. Each has a contest per constituency, see contests.sql. The election manager changes the status,
-- SCHEDULED, OPEN on polling day, CLOSED the day after and then DECLARED when the votes are counted. Times are virtual,
-- see sim-clock.sql
CREATE TABLE IF NOT EXISTS elections (
    id SERIAL PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    election_date DATE NOT NULL,
    type VARCHAR(12) NOT NULL CHECK (type IN ('NATIONAL', 'BY_ELECTION')),
    status VARCHAR(10) NOT NULL DEFAULT 'SCHEDULED' CHECK (status IN ('SCHEDULED', 'OPEN', 'CLOSED', 'DECLARED')),
    polls_open TIME NOT NULL DEFAULT '07:00',
    polls_close TIME NOT NULL DEFAULT '22:00',
    opened_at TIMESTAMP,
    closed_at TIMESTAMP,
    declared_at TIMESTAMP,
    created_by VARCHAR(20) NOT NULL DEFAULT 'admin' CHECK (created_by IN ('admin', 'election-manager', 'loader')),
    created TIMESTAMP NOT NULL DEFAULT sim_now(),
    CHECK (polls_open < polls_close)
);

CREATE INDEX IF NOT EXISTS idx_elections_status ON elections(status);
CREATE INDEX IF NOT EXISTS idx_elections_date ON elections(election_date);

COMMENT ON TABLE elections IS 'Parliamentary elections, general elections and by-elections.';
COMMENT ON COLUMN elections.status IS 'SCHEDULED, OPEN on polling day, CLOSED after it, DECLARED once counted, set by the election manager.';
COMMENT ON COLUMN elections.polls_open IS 'When voting starts on polling day, virtual UK time.';
COMMENT ON COLUMN elections.created_by IS 'admin, election-manager, a by-election for a vacancy, or loader.';
