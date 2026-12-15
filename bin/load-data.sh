#!/bin/bash

# This script orchestrates the loading of all data into the database.

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
# PROJECT_ROOT and USE_VENV can be overridden, e.g. by bin/kind-load-data.sh, which runs in the voters-loader image,
# which has no git repository and has the loaders' dependencies installed
PROJECT_ROOT="${PROJECT_ROOT:-$(git rev-parse --show-toplevel)}"
USE_VENV="${USE_VENV:-true}"
VENV_DIR="$PROJECT_ROOT/.venv"

# Source the database environment variables
DB_ENV_FILE="$PROJECT_ROOT/infra/db/db-env.sh"

if [[ -f "$DB_ENV_FILE" ]]; then
    source "$DB_ENV_FILE"
else
    echo "Warning: Database environment file not found. Using default local values."
    export PGHOST="${PGHOST:-localhost}"
    export PGPORT="${PGPORT:-5432}"
    export PGDATABASE="${PGDATABASE:-voters}"
    export PGUSER="${PGUSER:-postgres}"
    export PGPASSWORD="${PGPASSWORD:-password}"
fi

# Function to activate virtual environment
activate_venv() {
    echo "Activating virtual environment..."
    if [[ ! -f "${VENV_DIR}/bin/activate" ]]; then
        echo "Virtual environment not found, creating..."
        python3 -m venv "${VENV_DIR}"
    fi
    source "${VENV_DIR}/bin/activate"
}

# --- Configuration ---
# DATA_DIR and NUM_PEOPLE can be overridden, e.g. by bin/kind-load-data.sh
DATA_DIR="${DATA_DIR:-/data}"
CONSTITUENCIES_CSV="${DATA_DIR}/parl_constituencies_2025.csv"
CON_POSTCODES_CSV="${DATA_DIR}/postcodes_with_con.csv"
ADDRESSES_FOLDER="${DATA_DIR}/addresses"
NAMES_FOLDER="${DATA_DIR}/names/data"
UK_PLACES_CSV="${DATA_DIR}/uk_places.csv"
RESULTS_CSV="${DATA_DIR}/2024-results-by-constituency.csv"
NUM_PEOPLE="${NUM_PEOPLE:-100000}"
RANDOM_SEED=12345

echo "Loading data into database..."
echo "Using configuration:"
echo "  Constituencies CSV: ${CONSTITUENCIES_CSV}"
echo "  Constituency Postcodes CSV: ${CON_POSTCODES_CSV}"
echo "  Addresses Folder: ${ADDRESSES_FOLDER}"
echo "  Names Folder: ${NAMES_FOLDER}"
echo "  Number of People: ${NUM_PEOPLE}"
echo "  Random Seed: ${RANDOM_SEED}"

if [[ "${USE_VENV}" == "true" ]]; then
    activate_venv
    echo "Installing dependencies..."
    pip3 install -r "$SCRIPT_DIR/../db/requirements.txt"
fi

function run_python_loader() {
    local loader_script=$1
    shift # remove the script name from the arguments list
    echo "--- Running $loader_script ---"
    python3 "$SCRIPT_DIR/../db/$loader_script" "$@"
    if [ $? -ne 0 ]; then
        echo "Error: $loader_script failed. Aborting."
        exit 1
    fi
}

echo "Starting data loading process..."

# START_AT=marriages resumes a load stopped in load-synthetic-people.py's marriages, its people and deaths done
START_AT="${START_AT:-people}"
if [[ "${START_AT}" == "people" ]]; then
    run_python_loader "load-constituencies.py" --csv-file "$CONSTITUENCIES_CSV"
    run_python_loader "load-con-postcodes.py" --csv-file "$CON_POSTCODES_CSV"
    run_python_loader "load-names-from-csv.py" --names-data-folder "$NAMES_FOLDER" --random-seed "$RANDOM_SEED"
    run_python_loader "load-places.py" --addresses-folder "$ADDRESSES_FOLDER"
    run_python_loader "load-address-places.py" --input-folder "$ADDRESSES_FOLDER"
    run_python_loader "load-addresses.py" --input-folder "$ADDRESSES_FOLDER"
    # More addresses for a large population, about 2.4 people each, none for a small one
    run_python_loader "invent-addresses.py" --num-people "$NUM_PEOPLE" --random-seed "$RANDOM_SEED"
fi
run_python_loader "load-synthetic-people.py" --num-people "$NUM_PEOPLE" --random-seed "$RANDOM_SEED" --start-at "$START_AT"
run_python_loader "load-voters.py" --num-people "$NUM_PEOPLE" --random-seed "$RANDOM_SEED"
# The known test people, always loaded, before the citizens' users so theirs keep their usernames, and before the
# elections' candidates are chosen, as the simulator and loaders leave them alone
run_python_loader "load-test-people.py" --people-file "${DATA_DIR}/test-people.json"
# The users of the citizens so far, so they can sign in while the slower steps below run, the last step adds the rest
run_python_loader "load-users.py"
# At least 100 voters in every constituency, 1000 for a million or more citizens, then the 2024 general election
run_python_loader "top-up-constituencies.py" --random-seed "$RANDOM_SEED"
run_python_loader "load-election-results.py" --results-csv "$RESULTS_CSV" --constituencies-csv "$CONSTITUENCIES_CSV" \
    --random-seed "$RANDOM_SEED"
run_python_loader "load-users.py"

echo "Data loading process completed." 