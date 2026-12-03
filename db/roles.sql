-- Drop the table if it exists
DROP TABLE IF EXISTS roles CASCADE;

-- The roles a user can hold in a scope, see users.sql and docs/spec/access-control.md. A role's permissions are the
-- operations it allows, on the resources its scope allows them on, see scopes.sql. Users' contexts refer to roles by id
-- or name, so the ids are fixed
CREATE TABLE IF NOT EXISTS roles (
    id SERIAL PRIMARY KEY,
    name VARCHAR(20) UNIQUE NOT NULL,
    permissions TEXT[] NOT NULL,
    description VARCHAR(255)
);

COMMENT ON TABLE roles IS 'Roles a user can hold in a scope.';
COMMENT ON COLUMN roles.name IS 'The role''s name, used in users'' contexts as well as its id.';
COMMENT ON COLUMN roles.permissions IS 'The operations the role allows: READ, CREATE, UPDATE, DELETE, GRANT or REVOKE.';

INSERT INTO roles (id, name, permissions, description) VALUES
(1, 'READ', '{READ}', 'Read records'),
(2, 'UPDATE', '{READ,UPDATE}', 'Read and change records'),
(3, 'CREATE', '{READ,CREATE}', 'Read and create records'),
(4, 'DELETE', '{READ,DELETE}', 'Read and delete records'),
(5, 'ADMIN', '{READ,CREATE,UPDATE,DELETE}', 'Read, create, change and delete records'),
(6, 'GRANT', '{READ,GRANT}', 'Give users access, in the users scope'),
(7, 'REVOKE', '{READ,REVOKE}', 'Remove users'' access, in the users scope');

SELECT setval('roles_id_seq', (SELECT max(id) FROM roles));
