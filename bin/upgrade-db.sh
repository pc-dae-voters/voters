#!/usr/bin/env bash

# Brings a voters database that's already loaded up to date with db/*.sql, without reloading it: creates the tables
# added since it was loaded, in dependency order, then reruns db/extras.sql's indexes, views and functions. Tables that
# exist are kept, so it can be run again. Run by bin/kind-load-data.sh when the data is already loaded, and by
# bin/load-elections.sh
# Version: 1.1
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--debug]" >&2
    echo "This script creates the tables missing from the voters database, then reruns db/extras.sql. The database's" >&2
    echo "connection details are infra/db/db-env.sh's, or the PG* environment variables" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --debug) set -x; shift ;;
        --help) usage ;;
        *) echo "Unknown argument: $1" >&2; usage ;;
    esac
done

if [[ -f "${PROJECT_ROOT}/infra/db/db-env.sh" ]]; then
    # shellcheck source=/dev/null
    source "${PROJECT_ROOT}/infra/db/db-env.sh"
else
    export PGHOST="${PGHOST:-localhost}" PGPORT="${PGPORT:-5432}" PGDATABASE="${PGDATABASE:-voters}"
    export PGUSER="${PGUSER:-postgres}" PGPASSWORD="${PGPASSWORD:-password}"
fi

# Only warnings, not the notices about tables and indexes that already exist
export PGOPTIONS="${PGOPTIONS:-} -c client_min_messages=warning"

# The tables added since the first release, in dependency order: the SQL file and the table it creates
NEW_TABLES=(
    "sim-clock:sim_clock"
    "parties:parties"
    "elections:elections"
    "contests:contests"
    "candidates:candidates"
    "votes:votes"
    "vacancies:vacancies"
    "sim:sim_config"
    "voter-events:voter_events"
)

for entry in "${NEW_TABLES[@]}"; do
    file="${entry%%:*}"
    table="${entry#*:}"
    if [[ "$(psql -tAc "SELECT to_regclass('public.${table}') IS NOT NULL")" != "t" ]]; then
        echo "Creating ${table}"
        psql -v ON_ERROR_STOP=1 -q -f "${PROJECT_ROOT}/db/${file}.sql"
    fi
done

# Columns added to existing tables, ADD COLUMN IF NOT EXISTS is a no-op once they exist
if [[ -f "${PROJECT_ROOT}/db/upgrade-columns.sql" ]]; then
    psql -v ON_ERROR_STOP=1 -q -f "${PROJECT_ROOT}/db/upgrade-columns.sql"
fi

psql -v ON_ERROR_STOP=1 -q -f "${PROJECT_ROOT}/db/extras.sql"
echo "The database is up to date"
