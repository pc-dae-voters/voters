-- Drop the tables if they exist
DROP TABLE IF EXISTS votes CASCADE;
DROP TABLE IF EXISTS ballot_papers CASCADE;

-- The ballot is secret: ballot_papers records who has voted in a contest, so no one votes twice, and votes what was
-- voted, with a random id and no voter, time or sequence, so the two can't be matched. Both are inserted in one
-- transaction, holding a FOR SHARE lock on the election, which must be OPEN, see docs/spec/elections.md
CREATE TABLE IF NOT EXISTS ballot_papers (
    contest_id INTEGER NOT NULL REFERENCES contests(id) ON DELETE CASCADE,
    voter_id BIGINT NOT NULL REFERENCES voters(id) ON DELETE CASCADE,
    simulated BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (contest_id, voter_id)
);

CREATE TABLE IF NOT EXISTS votes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    contest_id INTEGER NOT NULL REFERENCES contests(id) ON DELETE CASCADE,
    candidate_id INTEGER NOT NULL REFERENCES candidates(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_votes_contest ON votes(contest_id);

COMMENT ON TABLE ballot_papers IS 'Who has voted in each contest, not how.';
COMMENT ON COLUMN ballot_papers.simulated IS 'Cast by the simulator for the voter.';
COMMENT ON TABLE votes IS 'The votes cast in each contest, with no link to the voter.';
