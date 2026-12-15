#!/usr/bin/env bash

# Load a subset of the data mounted at /data into the voters database, the voters-loader Job's command, see
# deploy/kind/voters-loader.yaml. The data is only loaded if the voters table is empty, so the Job can be recreated,
# e.g. when its image tag changes, without loading the data again
# Version: 2.0
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--force] [--debug]" >&2
    echo "This script waits for the voters database, then, if the voters table is empty, makes a subset of the data" >&2
    echo "folder DATA_DIR, default /data, in SUBSET_DIR, default /subset, using bin/make-data-subset.sh with" >&2
    echo "ADDRESS_FILES, default 5, address files and one in NAMES_SAMPLE, default 200, GB names, and runs" >&2
    echo "bin/load-data.sh with it, generating NUM_PEOPLE people, default 1000. FULL_DATA=true loads all of DATA_DIR," >&2
    echo "which takes hours. If the data is already loaded, it runs bin/load-elections.sh with DATA_DIR. The" >&2
    echo "database's connection details are the PGHOST, PGPORT, PGDATABASE, PGUSER and PGPASSWORD environment" >&2
    echo "variables" >&2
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
SUBSET_DIR="${SUBSET_DIR:-/subset}"
ADDRESS_FILES="${ADDRESS_FILES:-5}"
NAMES_SAMPLE="${NAMES_SAMPLE:-200}"
FULL_DATA="${FULL_DATA:-false}"
export NUM_PEOPLE="${NUM_PEOPLE:-1000}"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
export PROJECT_ROOT
export USE_VENV=false

for i in {1..60}; do
    if pg_isready -q; then
        break
    fi
    echo "Waiting for the database at ${PGHOST}:${PGPORT} (attempt ${i}/60)"
    sleep 5
done
pg_isready

# The data folder is mounted from the Mac, through the kind nodes, see deploy/kind/README.md
if [[ ! -f "${DATA_DIR}/parl_constituencies_2025.csv" ]]; then
    echo "${DATA_DIR}/parl_constituencies_2025.csv does not exist, is the data folder mounted on the kind nodes?" >&2
    exit 1
fi

# The voters-db image creates the tables when its data volume is initialised, see db/docker-init.sh
voters="$(psql -tAc 'SELECT count(*) FROM voters')"
if [[ "${voters}" != "0" && "${FORCE}" == "false" ]]; then
    echo "The voters table has ${voters} rows, the data is already loaded, use --force to load it again"
    # Bring the loaded database up to date with the image's schema and data, e.g. tables added since it was loaded
    # and the 2024 general election
    "${SCRIPT_DIR}/load-elections.sh"
    exit 0
fi

if [[ "${FULL_DATA}" != "true" ]]; then
    "${SCRIPT_DIR}/make-data-subset.sh" --data-folder "${DATA_DIR}" --output "${SUBSET_DIR}" \
        --address-files "${ADDRESS_FILES}" --names-sample "${NAMES_SAMPLE}"
    export DATA_DIR="${SUBSET_DIR}"
fi
"${SCRIPT_DIR}/load-data.sh"
echo "Loaded ${NUM_PEOPLE} people, $(psql -tAc 'SELECT count(*) FROM voters') voters"
