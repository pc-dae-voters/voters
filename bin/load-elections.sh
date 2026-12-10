#!/usr/bin/env bash

# Adds the elections to a voters database that's already loaded, without reloading it: brings the schema up to date
# with bin/upgrade-db.sh, loads the test people, tops up the constituencies with too few voters, loads the 2024 general
# election and adds the citizens' users. Every step keeps what's already there, so this can be run again. Run by
# bin/kind-load-data.sh when the data is already loaded
# Version: 1.0
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--debug]" >&2
    echo "This script upgrades the voters database's schema, then loads the test people, tops up the constituencies" >&2
    echo "and loads the 2024 general election from DATA_DIR, default /data. The database's connection details are" >&2
    echo "infra/db/db-env.sh's, or the PG* environment variables" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
DATA_DIR="${DATA_DIR:-/data}"
USE_VENV="${USE_VENV:-true}"
RANDOM_SEED=12345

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

"${SCRIPT_DIR}/upgrade-db.sh"

echo "--- Loading the test people ---"
python3 "${PROJECT_ROOT}/db/load-test-people.py" --people-file "${DATA_DIR}/test-people.json"
echo "--- Topping up the constituencies ---"
python3 "${PROJECT_ROOT}/db/top-up-constituencies.py" --random-seed "${RANDOM_SEED}"
echo "--- Loading the 2024 general election ---"
python3 "${PROJECT_ROOT}/db/load-election-results.py" --results-csv "${DATA_DIR}/2024-results-by-constituency.csv" \
    --constituencies-csv "${DATA_DIR}/parl_constituencies_2025.csv" --random-seed "${RANDOM_SEED}"
echo "--- Adding the citizens' users ---"
python3 "${PROJECT_ROOT}/db/load-users.py"
