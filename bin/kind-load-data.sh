#!/usr/bin/env bash

# Load the data subset in the voters-loader image into the voters database, the voters-loader Job's command, see
# deploy/kind/voters-loader.yaml. The data is only loaded if the voters table is empty, so the Job can be recreated,
# e.g. when its image tag changes, without loading the data again
# Version: 1.0
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--force] [--debug]" >&2
    echo "This script waits for the voters database, then runs bin/load-data.sh with the data in DATA_DIR, default" >&2
    echo "/data, generating NUM_PEOPLE people, default 1000, if the voters table is empty. The database's connection" >&2
    echo "details are the PGHOST, PGPORT, PGDATABASE, PGUSER and PGPASSWORD environment variables" >&2
    echo "  --force  Load the data even if the voters table isn't empty" >&2
    echo "  --debug  Enable debug mode (set -x)" >&2
    exit 1
}

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
FORCE=false

while [[ $# -gt 0 ]]; do
    case "$1" in
        --force) FORCE=true; shift ;;
        --debug) set -x; shift ;;
        --help) usage ;;
        *) echo "Unknown argument: $1" >&2; usage ;;
    esac
done

export DATA_DIR="${DATA_DIR:-/data}"
export NUM_PEOPLE="${NUM_PEOPLE:-1000}"
export PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
export USE_VENV=false

for i in {1..60}; do
    if pg_isready -q; then
        break
    fi
    echo "Waiting for the database at ${PGHOST}:${PGPORT} (attempt ${i}/60)"
    sleep 5
done
pg_isready

# The voters-db image creates the tables when its data volume is initialised, see db/docker-init.sh
voters="$(psql -tAc 'SELECT count(*) FROM voters')"
if [[ "${voters}" != "0" && "${FORCE}" == "false" ]]; then
    echo "The voters table has ${voters} rows, the data is already loaded, use --force to load it again"
    # Bring the loaded database up to date with the image's schema and data, e.g. tables added since it was loaded
    # and the 2024 general election
    "${SCRIPT_DIR}/load-elections.sh"
    exit 0
fi

"${SCRIPT_DIR}/load-data.sh"
echo "Loaded ${NUM_PEOPLE} people, $(psql -tAc 'SELECT count(*) FROM voters') voters"
