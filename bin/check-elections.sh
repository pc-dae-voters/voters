#!/usr/bin/env bash

# Checks the elections data in the voters database: every constituency has voters and a sitting member, each contest
# has one winner with the most votes, and prints the seats per party
# Version: 1.0
# Author: Paul Carlton (mailto:paul.carlton@dae.mn)

set -euo pipefail

function usage() {
    echo "usage: ${0} [--debug]" >&2
    echo "This script checks the elections in the voters database and prints the seats per party. The database's" >&2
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
    source "${PROJECT_ROOT}/infra/db/db-env.sh"
else
    export PGHOST="${PGHOST:-localhost}" PGPORT="${PGPORT:-5432}" PGDATABASE="${PGDATABASE:-voters}"
    export PGUSER="${PGUSER:-postgres}" PGPASSWORD="${PGPASSWORD:-password}"
fi

failures=0
function check() {
    local name=$1 sql=$2 count
    count="$(psql -tAc "${sql}")"
    if [[ "${count}" == "0" ]]; then
        echo "OK    ${name}"
    else
        echo "FAIL  ${name}: ${count}"
        failures=$((failures + 1))
    fi
}

check "constituencies without voters" \
    "SELECT count(*) FROM constituencies c WHERE NOT EXISTS
       (SELECT 1 FROM voter_constituencies v WHERE v.constituency_id = c.id)"
check "constituencies without a sitting member" \
    "SELECT count(*) FROM constituencies c WHERE NOT EXISTS (SELECT 1 FROM sitting_members m WHERE m.constituency_id = c.id)
       AND NOT EXISTS (SELECT 1 FROM vacancies v WHERE v.constituency_id = c.id AND v.filled_on IS NULL)"
check "declared contests without a winner" \
    "SELECT count(*) FROM contests ct JOIN elections e ON e.id = ct.election_id
       WHERE e.status = 'DECLARED' AND ct.winner_candidate_id IS NULL"
check "winners without the most votes" \
    "SELECT count(*) FROM contests ct JOIN candidates w ON w.id = ct.winner_candidate_id
       WHERE EXISTS (SELECT 1 FROM candidates o WHERE o.contest_id = ct.id AND o.votes > w.votes AND o.party_code <> 'INVALID')"

echo
echo "Seats per party"
psql -c "SELECT party_code AS party, count(*) AS seats FROM sitting_members GROUP BY party_code ORDER BY seats DESC"

[[ ${failures} -eq 0 ]]
