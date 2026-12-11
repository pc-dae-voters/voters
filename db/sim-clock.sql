-- Drop the table if it exists
DROP TABLE IF EXISTS sim_clock CASCADE;

-- The virtual clock the loaders, API, election manager and simulator use instead of the real time, see
-- docs/spec/elections.md. It has one row. The virtual time is calculated from an anchor, so it isn't written on every
-- tick: sim_now = anchor_sim + (real now - anchor_real) * effective_rate. Changes re-anchor at the current virtual
-- time, so the clock never jumps, and it never goes backwards. The virtual time is UK local time
CREATE TABLE IF NOT EXISTS sim_clock (
    id INTEGER PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    anchor_real TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    anchor_sim TIMESTAMP NOT NULL DEFAULT (clock_timestamp() AT TIME ZONE 'Europe/London'),
    rate NUMERIC NOT NULL DEFAULT 24 CHECK (rate BETWEEN 1 AND 1440),
    effective_rate NUMERIC NOT NULL DEFAULT 24 CHECK (effective_rate BETWEEN 1 AND 1440),
    paused BOOLEAN NOT NULL DEFAULT FALSE,
    processed_date DATE,
    updated TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

COMMENT ON TABLE sim_clock IS 'The virtual clock, one row, see sim_now().';
COMMENT ON COLUMN sim_clock.anchor_real IS 'The real time of the last change.';
COMMENT ON COLUMN sim_clock.anchor_sim IS 'The virtual time at anchor_real, UK local time.';
COMMENT ON COLUMN sim_clock.rate IS 'The requested rate, virtual seconds per real second, 1 (real time) to 1440 (a day a minute), 24 is a day an hour.';
COMMENT ON COLUMN sim_clock.effective_rate IS 'The rate the clock runs at, rate or lower, e.g. capped on polling day.';
COMMENT ON COLUMN sim_clock.processed_date IS 'The last virtual day the simulator finished processing, NULL before it first runs.';

INSERT INTO sim_clock DEFAULT VALUES;

-- The virtual time, the real UK time if the clock has no row
CREATE OR REPLACE FUNCTION sim_now() RETURNS TIMESTAMP AS $$
    SELECT COALESCE(
        (SELECT CASE WHEN paused THEN anchor_sim
                     ELSE anchor_sim + (clock_timestamp() - anchor_real) * effective_rate END
         FROM sim_clock WHERE id = 1),
        clock_timestamp() AT TIME ZONE 'Europe/London');
$$ LANGUAGE sql VOLATILE;

-- The virtual date
CREATE OR REPLACE FUNCTION sim_today() RETURNS DATE AS $$
    SELECT sim_now()::date;
$$ LANGUAGE sql VOLATILE;

-- Re-anchors the clock at the current virtual time, with the rates and pause given, NULL keeps the current value, so
-- a change never makes the clock jump
CREATE OR REPLACE FUNCTION sim_set_clock(new_rate NUMERIC DEFAULT NULL, new_effective_rate NUMERIC DEFAULT NULL,
                                         new_paused BOOLEAN DEFAULT NULL)
RETURNS TIMESTAMP AS $$
    UPDATE sim_clock SET anchor_sim = sim_now(), anchor_real = clock_timestamp(),
        rate = COALESCE(new_rate, rate),
        effective_rate = COALESCE(new_effective_rate, new_rate, effective_rate),
        paused = COALESCE(new_paused, paused), updated = clock_timestamp()
    WHERE id = 1
    RETURNING anchor_sim;
$$ LANGUAGE sql VOLATILE;

-- Moves the clock forward to the virtual time, an error if it's before the current virtual time
CREATE OR REPLACE FUNCTION sim_advance(target TIMESTAMP) RETURNS TIMESTAMP AS $$
DECLARE
    current_time_sim TIMESTAMP := sim_now();
BEGIN
    IF target < current_time_sim THEN
        RAISE EXCEPTION 'The clock can''t go backwards, from % to %', current_time_sim, target
            USING ERRCODE = 'check_violation';
    END IF;
    UPDATE sim_clock SET anchor_sim = target, anchor_real = clock_timestamp(), updated = clock_timestamp() WHERE id = 1;
    RETURN target;
END;
$$ LANGUAGE plpgsql VOLATILE;
