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
