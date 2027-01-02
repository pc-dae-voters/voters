-- Indexes, views and functions the API uses, created after the tables, and re-runnable, so it can be run on a loaded database,
-- see bin/load-users.sh. Run it again after recreating a table, which drops its indexes and views

-- "con-postcodes" without the quotes, Hibernate's @Formula qualifies quoted names with the entity's alias, see the
-- API's Address entity
CREATE OR REPLACE VIEW con_postcodes AS SELECT postcode, con_code FROM "con-postcodes";

-- The columns the API's access control and lists look records up by, e.g. a citizen's birth date and children, and
-- a voter's address
CREATE INDEX IF NOT EXISTS idx_births_citizen_id ON births(citizen_id);
CREATE INDEX IF NOT EXISTS idx_births_father_id ON births(father_id);
CREATE INDEX IF NOT EXISTS idx_births_mother_id ON births(mother_id);
CREATE INDEX IF NOT EXISTS idx_voters_address_id ON voters(address_id);
CREATE INDEX IF NOT EXISTS idx_marriages_partner1_id ON marriages(partner1_id);
CREATE INDEX IF NOT EXISTS idx_marriages_partner2_id ON marriages(partner2_id);
CREATE INDEX IF NOT EXISTS idx_addresses_postcode ON addresses(postcode);

-- Adds a user for each living citizen aged 18 or over who doesn't have one, with the password password-<citizen id>,
-- and removes the users of citizens who have died or are under 18. Citizens without a birth record are not added, as
-- their age is unknown. Ages are on the virtual date, see sim-clock.sql. only_citizen limits it to one citizen. rounds is the bcrypt cost, the API rehashes a password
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
           OR EXISTS (SELECT 1 FROM births b WHERE b.citizen_id = c.id AND b.date > sim_today() - INTERVAL '18 years'));
    GET DIAGNOSTICS n_removed = ROW_COUNT;

    INSERT INTO users (username, citizen_id, password)
    SELECT c.id::text, c.id, crypt('password-' || c.id, gen_salt('bf', rounds))
    FROM citizen c
    WHERE c.died IS NULL
      AND (only_citizen IS NULL OR c.id = only_citizen)
      AND EXISTS (SELECT 1 FROM births b WHERE b.citizen_id = c.id AND b.date <= sim_today() - INTERVAL '18 years')
      AND NOT EXISTS (SELECT 1 FROM births b WHERE b.citizen_id = c.id AND b.date > sim_today() - INTERVAL '18 years')
      AND NOT EXISTS (SELECT 1 FROM users u WHERE u.citizen_id = c.id)
    ON CONFLICT DO NOTHING;
    GET DIAGNOSTICS n_added = ROW_COUNT;

    RETURN QUERY SELECT n_added, n_removed;
END;
$$ LANGUAGE plpgsql;

-- Each address's constituency, its constituency_id or, as the loaders leave that unset, its postcode's, the same rule
-- as the API's Domicile.addressIn
CREATE INDEX IF NOT EXISTS idx_addresses_constituency_id ON addresses(constituency_id);
-- Set the constituency_id the loaders left unset from the postcode, the same answer as the view gives, so the view
-- joins "con-postcodes", 1.7 million rows, only for addresses added since; reloading "con-postcodes" doesn't change
-- the addresses set here
UPDATE addresses a SET constituency_id = c.id
FROM "con-postcodes" cp JOIN constituencies c ON c.code = cp.con_code
WHERE a.constituency_id IS NULL AND cp.postcode = a.postcode;
ANALYZE addresses;
CREATE OR REPLACE VIEW address_constituencies AS
SELECT a.id AS address_id,
       COALESCE(a.constituency_id, (SELECT c.id FROM "con-postcodes" cp JOIN constituencies c ON c.code = cp.con_code
                                    WHERE cp.postcode = a.postcode)) AS constituency_id
FROM addresses a;

-- Each voter's constituency, by their address
CREATE OR REPLACE VIEW voter_constituencies AS
SELECT v.id AS voter_id, v.citizen_id, v.address_id, ac.constituency_id, v.registration_date
FROM voters v
JOIN address_constituencies ac ON ac.address_id = v.address_id;

-- The voter register's history, see voter-events.sql: a row for each registration, move to another address and
-- removal, whoever makes it. A move's date is its new registration date, as the simulator sets it to the day of the
-- move, or else the virtual date
CREATE OR REPLACE FUNCTION record_voter_event() RETURNS TRIGGER AS $$
DECLARE
    from_id INTEGER;
    to_id INTEGER;
BEGIN
    IF TG_OP = 'UPDATE' AND OLD.address_id IS NOT DISTINCT FROM NEW.address_id THEN
        RETURN NULL;
    END IF;
    IF TG_OP IN ('UPDATE', 'DELETE') THEN
        SELECT constituency_id INTO from_id FROM address_constituencies WHERE address_id = OLD.address_id;
    END IF;
    IF TG_OP IN ('INSERT', 'UPDATE') THEN
        SELECT constituency_id INTO to_id FROM address_constituencies WHERE address_id = NEW.address_id;
    END IF;
    IF TG_OP = 'INSERT' THEN
        INSERT INTO voter_events (citizen_id, event_date, event, to_constituency_id)
        VALUES (NEW.citizen_id, COALESCE(NEW.registration_date, sim_today()), 'REGISTERED', to_id);
    ELSIF TG_OP = 'UPDATE' THEN
        INSERT INTO voter_events (citizen_id, event_date, event, from_constituency_id, to_constituency_id)
        VALUES (NEW.citizen_id,
                CASE WHEN NEW.registration_date IS DISTINCT FROM OLD.registration_date THEN NEW.registration_date
                     ELSE sim_today() END,
                'MOVED', from_id, to_id);
    ELSE
        INSERT INTO voter_events (citizen_id, event_date, event, from_constituency_id)
        VALUES (OLD.citizen_id, sim_today(), 'REMOVED', from_id);
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS voter_events ON voters;
CREATE TRIGGER voter_events AFTER INSERT OR DELETE OR UPDATE OF address_id ON voters
    FOR EACH ROW EXECUTE FUNCTION record_voter_event();

-- The aggregate statistics' changes between two dates look citizens up by the date they were born or died
CREATE INDEX IF NOT EXISTS idx_births_date ON births(date);
CREATE INDEX IF NOT EXISTS idx_citizen_died ON citizen(died);

-- The members of parliament on a date: for each constituency, the winner of its latest contest whose election was
-- declared by then, unless they had left a vacancy, by dying or resigning, that wasn't filled by then, see
-- docs/spec/elections.md. Elections loaded without a declaration time count from their polling day
CREATE OR REPLACE FUNCTION members_on(d DATE)
RETURNS TABLE (constituency_id INTEGER, contest_id INTEGER, election_id INTEGER, election_date DATE,
               candidate_id INTEGER, citizen_id INTEGER, party_code VARCHAR) AS $$
    SELECT latest.* FROM (
        SELECT DISTINCT ON (ct.constituency_id)
               ct.constituency_id, ct.id AS contest_id, e.id AS election_id, e.election_date,
               c.id AS candidate_id, c.citizen_id, c.party_code
        FROM contests ct
        JOIN elections e ON e.id = ct.election_id AND e.status = 'DECLARED'
             AND COALESCE(e.declared_at::date, e.election_date) <= d
        JOIN candidates c ON c.id = ct.winner_candidate_id
        ORDER BY ct.constituency_id, e.election_date DESC, ct.id DESC
    ) latest
    WHERE NOT EXISTS (SELECT 1 FROM vacancies v
                      WHERE v.contest_id = latest.contest_id AND v.vacated_on <= d
                        AND (v.filled_on IS NULL OR v.filled_on > d));
$$ LANGUAGE sql STABLE;

-- The members of parliament on the virtual date
CREATE OR REPLACE VIEW sitting_members AS SELECT * FROM members_on(sim_today());

-- The elections resources every signed in user can read (D5), and the elections and simulator scopes, see
-- docs/spec/elections.md section 7.4. Elections and parties are only managed nationally, as their records are in no
-- constituency, candidates by national admins or the contest's constituency's
UPDATE scopes SET resources = resources || '{"parties": ["READ"], "elections": ["READ"], "contests": ["READ"],
    "candidates": ["READ"], "vacancies": ["READ"], "parliament": ["READ"]}'::jsonb
WHERE name = 'reference';
INSERT INTO scopes (name, description, constituency_scoped, default_role_id, resources) VALUES
('elections', 'Manage elections, parties and candidates', TRUE, NULL,
 '{"elections": ["READ", "CREATE", "UPDATE", "DELETE"], "parties": ["READ", "CREATE", "UPDATE", "DELETE"], "candidates": ["READ", "CREATE", "UPDATE", "DELETE"], "contests": ["READ"], "vacancies": ["READ"]}'),
('simulator', 'Run the simulator: its clock, workers, rates and election forecasts', FALSE, NULL,
 '{"simulator": ["READ", "UPDATE"]}')
ON CONFLICT (name) DO UPDATE SET description = EXCLUDED.description,
    constituency_scoped = EXCLUDED.constituency_scoped, resources = EXCLUDED.resources;

-- The chat scope: national READ in it lets a user use the chat service, see docs/spec/access-control.md. No one has it
-- by default, the API gives it to its reader user, and load-test-people.py to the real people whose entry in
-- test-people.json has "chat": true
INSERT INTO scopes (name, description, constituency_scoped, default_role_id, resources) VALUES
('chat', 'Use the chat service', FALSE, NULL, '{"chat": ["READ"]}')
ON CONFLICT (name) DO UPDATE SET description = EXCLUDED.description,
    constituency_scoped = EXCLUDED.constituency_scoped, default_role_id = EXCLUDED.default_role_id,
    resources = EXCLUDED.resources;
