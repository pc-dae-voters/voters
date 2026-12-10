-- Drop the table if it exists
DROP TABLE IF EXISTS candidates CASCADE;

-- The candidates in each contest. Every contest has an INVALID candidate, with no citizen, which holds the spoilt
-- ballots. A party has one candidate per contest, except IND, independents. The votes are set when the election is
-- declared
CREATE TABLE IF NOT EXISTS candidates (
    id SERIAL PRIMARY KEY,
    contest_id INTEGER NOT NULL REFERENCES contests(id) ON DELETE CASCADE,
    party_code VARCHAR(10) NOT NULL REFERENCES parties(code) ON UPDATE CASCADE,
    citizen_id INTEGER REFERENCES citizen(id),
    votes INTEGER CHECK (votes >= 0),
    nominated_by VARCHAR(20) NOT NULL DEFAULT 'admin' CHECK (nominated_by IN ('admin', 'simulator', 'loader')),
    CHECK ((party_code = 'INVALID') = (citizen_id IS NULL)),
    UNIQUE (contest_id, citizen_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_candidates_party ON candidates(contest_id, party_code) WHERE party_code <> 'IND';
CREATE INDEX IF NOT EXISTS idx_candidates_contest ON candidates(contest_id);
CREATE INDEX IF NOT EXISTS idx_candidates_citizen ON candidates(citizen_id);

COMMENT ON TABLE candidates IS 'The candidates in each contest, INVALID holds the spoilt ballots.';
COMMENT ON COLUMN candidates.votes IS 'The votes, NULL until the election is declared.';
COMMENT ON COLUMN candidates.nominated_by IS 'admin, simulator or loader.';

ALTER TABLE contests DROP CONSTRAINT IF EXISTS fk_contests_winner;
ALTER TABLE contests ADD CONSTRAINT fk_contests_winner FOREIGN KEY (winner_candidate_id) REFERENCES candidates(id)
    ON DELETE SET NULL;
