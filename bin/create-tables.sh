#!/usr/bin/env bash

# Create tables in the Voters database from SQL files.
# Version: 1.5
# Author: Gemini (Daemon Consulting Software Engineer)

set -euo pipefail

# Define available tables and their dependencies
declare -A TABLE_DEPENDENCIES=(
    ["countries"]=""
    ["places"]="countries"
    ["constituencies"]=""
    ["con-postcodes"]="constituencies"
    ["addresses"]="places"
    ["citizen-status"]=""
    ["first-names"]=""
    ["surnames"]=""
    ["citizen"]="citizen-status first-names surnames"
    ["voters"]="addresses citizen"
    ["births"]="citizen first-names surnames places"
    ["citizen-changes"]="citizen"
    ["marriages"]="citizen"
    ["roles"]=""
    ["scopes"]="roles"
    ["sim-clock"]=""
    ["users"]="citizen sim-clock"
    ["auth-keys"]=""
    ["parties"]=""
    ["elections"]="sim-clock"
    ["contests"]="elections constituencies"
    ["candidates"]="contests parties citizen"
    ["votes"]="candidates voters"
    ["vacancies"]="candidates"
    ["sim"]="elections citizen sim-clock"
    ["voter-events"]="voters constituencies con-postcodes sim-clock"
)

function usage() {
    echo "usage: ${0} [--help] [--debug] [--delete] [--tables TABLE1,TABLE2,...]" >&2
    echo "This script connects to the RDS database and creates/updates the tables" >&2
    echo "defined in the .sql files in the 'voters/db' directory." >&2
    echo "  --help     Display this help message" >&2
    echo "  --debug    Enable debug mode (set -x)" >&2
    echo "  --delete   Delete existing tables before creating new ones" >&2
    echo "  --tables   Comma-separated list of tables to create/update" >&2
    echo "  --no-dependencies  Only create the --tables, not the tables they depend on, whose SQL drops and" >&2
    echo "             recreates them, e.g. to add the users tables to a loaded database" >&2
    echo "             Available tables: ${!TABLE_DEPENDENCIES[*]}" >&2
}

function get_dependent_tables() {
    local table=$1
    local deps=()
    local visited=()
    
    function visit() {
        local t=$1
        if [[ " ${visited[*]} " =~ " ${t} " ]]; then
            return
        fi
        visited+=("$t")
        local dep=${TABLE_DEPENDENCIES[$t]}
        if [[ -n "$dep" ]]; then
            for d in $dep; do
                visit "$d"
            done
        fi
        deps+=("$t")
    }
    
    visit "$table"
    echo "${deps[@]}"
}

function delete_table() {
    local table=$1
    echo "Dropping table ${table}..."
    psql -v ON_ERROR_STOP=1 -c "DROP TABLE IF EXISTS \"${table}\" CASCADE;"
}

# Parse command line arguments
DELETE_TABLES=false
SELECTED_TABLES=""
DEBUG=false
WITH_DEPENDENCIES=true

while [[ $# -gt 0 ]]; do
    case $1 in
        --help)
            usage
            exit 0
            ;;
        --debug)
            DEBUG=true
            shift
            ;;
        --delete)
            DELETE_TABLES=true
            shift
            ;;
        --no-dependencies)
            WITH_DEPENDENCIES=false
            shift
            ;;
        --tables)
            SELECTED_TABLES=$2
            shift 2
            ;;
        *)
            echo "Unknown option: $1" >&2
            usage
            exit 1
            ;;
    esac
done

if [[ "$DEBUG" == "true" ]]; then
    set -x
fi

# Check for psql dependency
if ! command -v psql &> /dev/null; then
    echo "Error: psql is not installed or not in your PATH." >&2
    echo "Please install the PostgreSQL client tools." >&2
    exit 1
fi

SCRIPT_DIR=$( cd -- "$( dirname -- "${BASH_SOURCE[0]}" )" &> /dev/null && pwd )
DB_DIR="$SCRIPT_DIR/../db"

# Source the database environment variables
DB_ENV_FILE="$SCRIPT_DIR/../infra/db/db-env.sh"

if [[ -f "$DB_ENV_FILE" ]]; then
    echo "Loading database environment file..."
    source "$DB_ENV_FILE"
else
    echo "Warning: Database environment file not found. Using default local values."
    export PGHOST="${PGHOST:-localhost}"
    export PGPORT="${PGPORT:-5432}"
    export PGDATABASE="${PGDATABASE:-voters}"
    export PGUSER="${PGUSER:-postgres}"
    export PGPASSWORD="${PGPASSWORD:-password}"
fi

echo "Successfully fetched connection details."
echo "Host: ${PGHOST}"
echo "Port: ${PGPORT}"
echo "Database: ${PGDATABASE}"
echo "User: ${PGUSER}"

# Process selected tables
if [[ -n "$SELECTED_TABLES" ]]; then
    # Convert comma-separated list to array
    IFS=',' read -ra REQUESTED_TABLES <<< "$SELECTED_TABLES"
    
    # Validate requested tables
    for table in "${REQUESTED_TABLES[@]}"; do
        if [[ ! -v "TABLE_DEPENDENCIES[$table]" ]]; then
            echo "Error: Unknown table '$table'" >&2
            echo "Available tables: ${!TABLE_DEPENDENCIES[*]}" >&2
            exit 1
        fi
    done
    
    # Get all required tables including dependencies
    SQL_FILES=()
    for table in "${REQUESTED_TABLES[@]}"; do
        if [[ "$WITH_DEPENDENCIES" == "false" ]]; then
            SQL_FILES+=("${table}.sql")
            continue
        fi
        deps=($(get_dependent_tables "$table"))
        for dep in "${deps[@]}"; do
            SQL_FILES+=("${dep}.sql")
        done
    done
    
    # Remove duplicates, keeping the first, so dependencies stay before the tables that need them
    SQL_FILES=($(printf "%s\n" "${SQL_FILES[@]}" | awk '!seen[$0]++'))
else
    # Use all tables in dependency order
    SQL_FILES=(
        "countries.sql"
        "places.sql"
        "constituencies.sql"
        "con-postcodes.sql"
        "addresses.sql"
        "citizen-status.sql"
        "first-names.sql"
        "surnames.sql"
        "citizen.sql"
        "voters.sql"
        "births.sql"
        "citizen-changes.sql"
        "marriages.sql"
        "sim-clock.sql"
        "roles.sql"
        "scopes.sql"
        "users.sql"
        "auth-keys.sql"
        "parties.sql"
        "elections.sql"
        "contests.sql"
        "candidates.sql"
        "votes.sql"
        "vacancies.sql"
        "sim.sql"
        "voter-events.sql"
        "extras.sql"
    )
fi

# Return to the db directory to execute SQL files, it is next to this script's directory, so the script also works
# outside a git checkout, e.g. in the voters-db image, see db/Dockerfile
cd "${DB_DIR}"

echo "Executing SQL scripts..."
for file in "${SQL_FILES[@]}"; do
    table_name=${file%.sql}
    if [[ "$DELETE_TABLES" == "true" ]]; then
        delete_table "$table_name"
    fi
    echo " - Running ${file}..."
    # Stop at the first error, rather than carry on and report success
    psql -v ON_ERROR_STOP=1 -f "$file"
done

echo "All tables created successfully." 