-- Indexes on the columns the API's access control and lists look records up by, e.g. a citizen's birth date and
-- children, and a voter's address. IF NOT EXISTS, so it can be run on a loaded database, see bin/load-users.sh
CREATE INDEX IF NOT EXISTS idx_births_citizen_id ON births(citizen_id);
CREATE INDEX IF NOT EXISTS idx_births_father_id ON births(father_id);
CREATE INDEX IF NOT EXISTS idx_births_mother_id ON births(mother_id);
CREATE INDEX IF NOT EXISTS idx_voters_address_id ON voters(address_id);
CREATE INDEX IF NOT EXISTS idx_marriages_partner1_id ON marriages(partner1_id);
CREATE INDEX IF NOT EXISTS idx_marriages_partner2_id ON marriages(partner2_id);
CREATE INDEX IF NOT EXISTS idx_addresses_postcode ON addresses(postcode);
