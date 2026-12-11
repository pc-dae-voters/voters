-- Drop the table if it exists
DROP TABLE IF EXISTS contests CASCADE;

-- An election in a constituency, a general election has one per constituency, a by-election one. The winner is set
-- when the election is declared, a foreign key added by candidates.sql
CREATE TABLE IF NOT EXISTS contests (
    id SERIAL PRIMARY KEY,
    election_id INTEGER NOT NULL REFERENCES elections(id) ON DELETE CASCADE,
    constituency_id INTEGER NOT NULL REFERENCES constituencies(id),
    electorate INTEGER CHECK (electorate >= 0),
    winner_candidate_id INTEGER,
    UNIQUE (election_id, constituency_id)
);

CREATE INDEX IF NOT EXISTS idx_contests_constituency ON contests(constituency_id);

COMMENT ON TABLE contests IS 'An election in a constituency.';
COMMENT ON COLUMN contests.electorate IS 'The eligible electors, counted when the poll opens.';
COMMENT ON COLUMN contests.winner_candidate_id IS 'The winning candidate, set when the election is declared.';
