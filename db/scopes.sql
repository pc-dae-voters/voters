-- Drop the table if it exists
DROP TABLE IF EXISTS scopes CASCADE;

-- The scopes, or groups, a user can be given roles in, see users.sql and docs/spec/access-control.md. A scope's resources
-- are the API's resources, /api/<resource>, it covers, with the operations a role in the scope can perform on them. A
-- role's permissions outside these are ignored. New scopes can be added without changing the API
CREATE TABLE IF NOT EXISTS scopes (
    id SERIAL PRIMARY KEY,
    name VARCHAR(50) UNIQUE NOT NULL,
    description VARCHAR(255),
    constituency_scoped BOOLEAN NOT NULL DEFAULT TRUE,
    default_role_id INTEGER REFERENCES roles(id),
    resources JSONB NOT NULL
);

COMMENT ON TABLE scopes IS 'Scopes, or groups, users can be given roles in.';
COMMENT ON COLUMN scopes.name IS 'The scope''s name, the key in users'' contexts.';
COMMENT ON COLUMN scopes.constituency_scoped IS 'Whether roles can be given per constituency, otherwise only nationally.';
COMMENT ON COLUMN scopes.default_role_id IS 'The national role every signed in user has in the scope, if any.';
COMMENT ON COLUMN scopes.resources IS 'The resources the scope covers, with the operations allowed on each, e.g. {"voters": ["READ", "UPDATE"]}.';

-- deaths is the operation that records a citizen's death, PUT /api/citizens/{id}/deceased
INSERT INTO scopes (name, description, constituency_scoped, default_role_id, resources) VALUES
('voters', 'Manage voter registrations and their addresses', TRUE, NULL,
 '{"voters": ["READ", "CREATE", "UPDATE", "DELETE"], "addresses": ["READ", "CREATE", "UPDATE", "DELETE"], "citizens": ["READ"]}'),
('registrars', 'Manage births, deaths, marriages and divorces', TRUE, NULL,
 '{"births": ["READ", "CREATE", "UPDATE", "DELETE"], "marriages": ["READ", "CREATE", "UPDATE", "DELETE"], "deaths": ["UPDATE"], "citizens": ["READ"]}'),
('locations', 'Manage addresses, postcodes, places, constituencies and countries', TRUE, NULL,
 '{"addresses": ["READ", "CREATE", "UPDATE", "DELETE"], "postcodes": ["READ", "CREATE", "UPDATE", "DELETE"], "places": ["READ", "CREATE", "UPDATE", "DELETE"], "constituencies": ["READ", "CREATE", "UPDATE", "DELETE"], "countries": ["READ", "CREATE", "UPDATE", "DELETE"]}'),
('citizens', 'Manage citizenship, citizens, their status, names and record changes', FALSE, NULL,
 '{"citizens": ["READ", "CREATE", "UPDATE", "DELETE"], "citizen-changes": ["READ", "CREATE", "UPDATE", "DELETE"], "citizen-statuses": ["READ", "CREATE", "UPDATE", "DELETE"], "first-names": ["READ", "CREATE", "UPDATE", "DELETE"], "surnames": ["READ", "CREATE", "UPDATE", "DELETE"], "deaths": ["UPDATE"]}'),
('users', 'Manage users and their access', TRUE, NULL,
 '{"users": ["READ", "CREATE", "UPDATE", "DELETE", "GRANT", "REVOKE"]}'),
('reference', 'Reference data every signed in user can read', FALSE, 1,
 '{"constituencies": ["READ"], "countries": ["READ"], "places": ["READ"], "first-names": ["READ"], "surnames": ["READ"], "citizen-statuses": ["READ"]}');
