-- Drop the tables if they exist
DROP TABLE IF EXISTS sim_config, sim_election_settings, sim_shards, sim_tasks, sim_events, sim_excluded_citizens CASCADE;

-- The simulator's tables, see docs/spec/elections.md. The simulator's API, sim-api, writes the configuration and the
-- elections' forecasts, its manager, sim-manager, assigns constituencies to workers and creates their daily tasks

-- The simulator's settings, the keys and values sim-api accepts are in docs/spec/elections.md
CREATE TABLE IF NOT EXISTS sim_config (
    key VARCHAR(100) PRIMARY KEY,
    value JSONB NOT NULL,
    updated TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

COMMENT ON TABLE sim_config IS 'The simulator''s settings, population rates, voting and workers.';

-- workers.count isn't set, so the sim-manager's SIM_WORKERS, 2 by default, applies until it's set through sim-api
INSERT INTO sim_config (key, value) VALUES
('births.perThousand', '10'),
('deaths.gompertzA', '0.00003'),
('deaths.gompertzB', '0.1'),
('deaths.infant', '0.004'),
('registration.at18Probability', '0.9'),
('registration.maxDelayDays', '30'),
('marriages.perThousandAdults', '4'),
('divorces.perThousandMarriages', '8'),
('moves.perThousandHouseholds', '90'),
('moves.otherConstituencyShare', '0.3'),
('immigration.perThousand', '5'),
('nominations.daysBefore', '19'),
('nominations.autoFill', '"NATIONAL_AND_BY_ELECTION"'),
('pollingDayMaxRate', '24'),
('voting.enabled', 'true'),
('voting.hourlyWeights', '{"7": 8, "8": 9, "9": 6, "10": 5, "11": 5, "12": 5, "13": 5, "14": 5, "15": 5, "16": 6, "17": 8, "18": 9, "19": 9, "20": 8, "21": 7}'),
('voting.defaultTurnout', '0.6'),
('voting.spoiltShare', '0.003'),
('voting.localNoise', '0.02');

-- Each election's forecast, the turnout and vote shares the simulator's voters follow, editable until polling day
CREATE TABLE IF NOT EXISTS sim_election_settings (
    election_id INTEGER PRIMARY KEY REFERENCES elections(id) ON DELETE CASCADE,
    settings JSONB NOT NULL,
    locked BOOLEAN NOT NULL DEFAULT FALSE,
    updated TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

COMMENT ON TABLE sim_election_settings IS 'Each election''s forecast: turnout, vote shares and swing model.';
COMMENT ON COLUMN sim_election_settings.locked IS 'Locked when polling day starts.';

-- The constituencies each simulator worker looks after, rewritten with a new epoch when the worker count or population
-- changes, between simulated days
CREATE TABLE IF NOT EXISTS sim_shards (
    shard INTEGER PRIMARY KEY,
    constituency_ids INTEGER[] NOT NULL,
    voters BIGINT NOT NULL DEFAULT 0,
    epoch INTEGER NOT NULL
);

COMMENT ON TABLE sim_shards IS 'The constituencies each simulator worker, sim-worker-<shard>, looks after.';

-- The work for each worker on each simulated day, claimed with SELECT ... FOR UPDATE SKIP LOCKED
CREATE TABLE IF NOT EXISTS sim_tasks (
    id BIGSERIAL PRIMARY KEY,
    sim_date DATE NOT NULL,
    shard INTEGER NOT NULL,
    epoch INTEGER NOT NULL,
    kind VARCHAR(20) NOT NULL DEFAULT 'DAILY',
    status VARCHAR(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    params JSONB NOT NULL DEFAULT '{}',
    counts JSONB,
    attempts INTEGER NOT NULL DEFAULT 0,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    error TEXT,
    UNIQUE (sim_date, shard, kind, epoch)
);

CREATE INDEX IF NOT EXISTS idx_sim_tasks_status ON sim_tasks(status, shard);

COMMENT ON TABLE sim_tasks IS 'Each worker''s work for a simulated day.';

-- The totals of each simulated day's events
CREATE TABLE IF NOT EXISTS sim_events (
    sim_date DATE PRIMARY KEY,
    counts JSONB NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

COMMENT ON TABLE sim_events IS 'The totals of each simulated day''s events, e.g. {"births": 27, "deaths": 25}.';

-- Citizens the simulator never acts for, e.g. the test people, see load-test-people.py
CREATE TABLE IF NOT EXISTS sim_excluded_citizens (
    citizen_id INTEGER PRIMARY KEY REFERENCES citizen(id) ON DELETE CASCADE,
    reason VARCHAR(255)
);

COMMENT ON TABLE sim_excluded_citizens IS 'Citizens the simulator never votes, moves, marries or kills.';
