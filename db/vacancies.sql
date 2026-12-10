-- Drop the table if it exists
DROP TABLE IF EXISTS vacancies CASCADE;

-- Seats left vacant by a sitting member's death, found by the election manager, which calls a by-election, or
-- resignation, recorded when an admin schedules a by-election for a seat whose member is still sitting. Filled when the
-- by-election is declared, see docs/spec/elections.md
CREATE TABLE IF NOT EXISTS vacancies (
    id SERIAL PRIMARY KEY,
    constituency_id INTEGER NOT NULL REFERENCES constituencies(id),
    member_citizen_id INTEGER REFERENCES citizen(id),
    party_code VARCHAR(10) REFERENCES parties(code) ON UPDATE CASCADE,
    contest_id INTEGER REFERENCES contests(id) ON DELETE SET NULL,
    vacated_on DATE NOT NULL,
    reason VARCHAR(12) NOT NULL CHECK (reason IN ('DEATH', 'RESIGNATION')),
    by_election_id INTEGER REFERENCES elections(id) ON DELETE SET NULL,
    filled_on DATE
);

-- A seat has at most one open vacancy
CREATE UNIQUE INDEX IF NOT EXISTS uq_vacancies_open ON vacancies(constituency_id) WHERE filled_on IS NULL;

COMMENT ON TABLE vacancies IS 'Seats left vacant by a member''s death or resignation.';
COMMENT ON COLUMN vacancies.contest_id IS 'The contest the departing member won.';
COMMENT ON COLUMN vacancies.by_election_id IS 'The by-election that fills the seat.';
COMMENT ON COLUMN vacancies.filled_on IS 'When the by-election was declared, NULL while the seat is vacant.';
