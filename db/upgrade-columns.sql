-- Columns added to tables after the first release, run by bin/upgrade-db.sh on a database that's already loaded. A new
-- database gets them from the tables' own SQL files. Re-runnable
ALTER TABLE addresses ADD COLUMN IF NOT EXISTS invented BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE "con-postcodes" ADD COLUMN IF NOT EXISTS invented BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE users ADD COLUMN IF NOT EXISTS real_person BOOLEAN NOT NULL DEFAULT FALSE;
