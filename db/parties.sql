-- Drop the table if it exists
DROP TABLE IF EXISTS parties CASCADE;

-- Political parties, see docs/spec/elections.md. INVALID holds each contest's spoilt ballots, IND is every independent
-- candidate, SPK is the Speaker. The colours are used by the parliament's chamber and the results' charts
CREATE TABLE IF NOT EXISTS parties (
    code VARCHAR(10) PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    colour CHAR(7) NOT NULL DEFAULT '#999999' CHECK (colour ~ '^#[0-9A-Fa-f]{6}$'),
    abstains BOOLEAN NOT NULL DEFAULT FALSE
);

COMMENT ON TABLE parties IS 'Political parties, plus IND, independents, SPK, the Speaker, and INVALID, spoilt ballots.';
COMMENT ON COLUMN parties.code IS 'The party''s short code, e.g. LAB.';
COMMENT ON COLUMN parties.colour IS 'The party''s colour, #RRGGBB.';
COMMENT ON COLUMN parties.abstains IS 'Whether the party''s members don''t take their seats, e.g. Sinn Féin.';

INSERT INTO parties (code, name, colour, abstains) VALUES
('CON', 'Conservative and Unionist Party', '#0087DC', FALSE),
('LAB', 'Labour Party', '#E4003B', FALSE),
('LD', 'Liberal Democrats', '#FAA61A', FALSE),
('RUK', 'Reform UK', '#12B6CF', FALSE),
('GREEN', 'Green Party', '#02A95B', FALSE),
('SNP', 'Scottish National Party', '#FDF38E', FALSE),
('PC', 'Plaid Cymru', '#005B54', FALSE),
('DUP', 'Democratic Unionist Party', '#D46A4C', FALSE),
('SF', 'Sinn Féin', '#326760', TRUE),
('SDLP', 'Social Democratic and Labour Party', '#2AA82C', FALSE),
('UUP', 'Ulster Unionist Party', '#48A5EE', FALSE),
('APNI', 'Alliance Party of Northern Ireland', '#F6CB2F', FALSE),
('TUV', 'Traditional Unionist Voice', '#0C3A6A', FALSE),
('SPK', 'Speaker', '#7F7F7F', FALSE),
('IND', 'Independent', '#C8C8C8', FALSE),
('INVALID', 'Invalid', '#4D4D4D', FALSE);
