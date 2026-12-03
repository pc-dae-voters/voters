#!/usr/bin/env bash

# Adds the users to a database that's already loaded, without reloading the data: creates the access control tables
# if they don't exist, and db/extras.sql's indexes and views, then loads the test people, DATA_DIR/test-people.json,
# and adds a user for each living adult citizen. Both loaders keep what's already there, so this can be run again, e.g. after changing test-people.json
# Version: 1.0
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--debug]" >&2
    echo "This script adds the access control tables to the voters database if they don't exist, then loads the" >&2
    echo "test people in DATA_DIR/test-people.json, default /data, and the citizens' users. The database's" >&2
    echo "connection details are infra/db/db-env.sh's, or the PG* environment variables" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
DATA_DIR="${DATA_DIR:-/data}"
USE_VENV="${USE_VENV:-true}"

while [[ $# -gt 0 ]]; do
    case "$1" in
        --debug) set -x; shift ;;
        --help) usage ;;
        *) echo "Unknown argument: $1" >&2; usage ;;
    esac
done

if [[ -f "${PROJECT_ROOT}/infra/db/db-env.sh" ]]; then
    source "${PROJECT_ROOT}/infra/db/db-env.sh"
else
    export PGHOST="${PGHOST:-localhost}" PGPORT="${PGPORT:-5432}" PGDATABASE="${PGDATABASE:-voters}"
    export PGUSER="${PGUSER:-postgres}" PGPASSWORD="${PGPASSWORD:-password}"
fi

if [[ "${USE_VENV}" == "true" ]]; then
    if [[ ! -f "${PROJECT_ROOT}/.venv/bin/activate" ]]; then
        python3 -m venv "${PROJECT_ROOT}/.venv"
        "${PROJECT_ROOT}/.venv/bin/pip3" install -q -r "${PROJECT_ROOT}/db/requirements.txt"
    fi
    source "${PROJECT_ROOT}/.venv/bin/activate"
fi

if [[ "$(psql -tAc "SELECT to_regclass('public.users') IS NOT NULL")" != "t" ]]; then
    echo "Creating the access control tables"
    "${SCRIPT_DIR}/create-tables.sh" --tables roles,scopes,users,auth-keys --no-dependencies
fi

# Indexes and views added since the data was loaded, they already exist in a new database
psql -v ON_ERROR_STOP=1 -q -f "${PROJECT_ROOT}/db/extras.sql"

python3 "${PROJECT_ROOT}/db/load-test-people.py" --people-file "${DATA_DIR}/test-people.json"
python3 "${PROJECT_ROOT}/db/load-users.py"
