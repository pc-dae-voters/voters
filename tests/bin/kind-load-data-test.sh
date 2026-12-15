#!/usr/bin/env bash

# Tests bin/kind-load-data.sh, the voters-loader Job's command, with stand-ins for the database tools and the loaders:
# that it loads a subset of the data folder into an empty database, all of it with FULL_DATA=true, only upgrades a
# loaded one, and fails if the data folder isn't mounted. Run by CI, see .github/workflows/ci.yaml
# Usage: tests/bin/kind-load-data-test.sh
# The stand-ins are written with single quotes, they expand their variables when they run
# shellcheck disable=SC2016

set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
ROOT_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
failures=0

function fail() {
    echo "FAIL: $*" >&2
    failures=$((failures + 1))
}

# The scripts as they are in the image, /opt/voters/bin, with stand-ins for the loaders, which record their DATA_DIR
mkdir -p "${WORK}/bin" "${WORK}/stubs"
cp "${ROOT_DIR}/bin/kind-load-data.sh" "${ROOT_DIR}/bin/make-data-subset.sh" "${WORK}/bin/"
for script in load-data.sh load-elections.sh; do
    printf '#!/usr/bin/env bash\necho "%s DATA_DIR=${DATA_DIR} NUM_PEOPLE=${NUM_PEOPLE}" >> "${CALLS}"\n' "${script}" \
        > "${WORK}/bin/${script}"
done
# pg_isready succeeds, psql prints VOTERS, the voters table's row count
printf '#!/usr/bin/env bash\nexit 0\n' > "${WORK}/stubs/pg_isready"
printf '#!/usr/bin/env bash\necho "${VOTERS}"\n' > "${WORK}/stubs/psql"
chmod +x "${WORK}"/bin/*.sh "${WORK}"/stubs/*
export PATH="${WORK}/stubs:${PATH}" CALLS="${WORK}/calls.txt" PGHOST=voters-db PGPORT=5432

# A data folder with 6 address files
DATA="${WORK}/data"
mkdir -p "${DATA}/addresses" "${DATA}/names/data"
echo "short_code,name" > "${DATA}/parl_constituencies_2025.csv"
echo "results" > "${DATA}/2024-results-by-constituency.csv"
printf 'postcode,short_code\nAA1 1AA,C1\n' > "${DATA}/postcodes_with_con.csv"
for i in 1 2 3 4 5 6; do printf '"%s Street",AA1 1AA\n' "${i}" > "${DATA}/addresses/addresses-${i}.csv"; done
seq 1 1000 | sed 's/^/name/' > "${DATA}/names/data/GB.csv"

function run() {
    local name="$1"
    shift
    : > "${CALLS}"
    rm -rf "${WORK}/subset"
    echo "--- ${name} ---"
    env DATA_DIR="${DATA}" SUBSET_DIR="${WORK}/subset" "$@" "${WORK}/bin/kind-load-data.sh"
}

run "An empty database" VOTERS=0
grep -qx "load-data.sh DATA_DIR=${WORK}/subset NUM_PEOPLE=1000" "${CALLS}" || fail "load-data.sh didn't load the subset: $(cat "${CALLS}")"
if [[ "$(find "${WORK}/subset/addresses" -name '*.csv' | wc -l)" -ne 5 ]]; then fail "the subset hasn't 5 address files"; fi
if [[ "$(wc -l < "${WORK}/subset/names/data/GB.csv")" -ne 5 ]]; then fail "the subset hasn't one in 200 names"; fi

run "The subset's settings" VOTERS=0 ADDRESS_FILES=2 NAMES_SAMPLE=10 NUM_PEOPLE=50
grep -qx "load-data.sh DATA_DIR=${WORK}/subset NUM_PEOPLE=50" "${CALLS}" || fail "load-data.sh didn't load 50 people: $(cat "${CALLS}")"
if [[ "$(find "${WORK}/subset/addresses" -name '*.csv' | wc -l)" -ne 2 ]]; then fail "ADDRESS_FILES=2 wasn't used"; fi
if [[ "$(wc -l < "${WORK}/subset/names/data/GB.csv")" -ne 100 ]]; then fail "NAMES_SAMPLE=10 wasn't used"; fi

run "FULL_DATA=true" VOTERS=0 FULL_DATA=true
grep -qx "load-data.sh DATA_DIR=${DATA} NUM_PEOPLE=1000" "${CALLS}" || fail "load-data.sh didn't load all the data: $(cat "${CALLS}")"
if [[ -e "${WORK}/subset" ]]; then fail "a subset was made with FULL_DATA=true"; fi

run "A loaded database" VOTERS=750
grep -qx "load-elections.sh DATA_DIR=${DATA} NUM_PEOPLE=1000" "${CALLS}" || fail "load-elections.sh didn't run with the data folder: $(cat "${CALLS}")"
if grep -q "load-data.sh" "${CALLS}"; then fail "load-data.sh ran on a loaded database"; fi
if [[ -e "${WORK}/subset" ]]; then fail "a subset was made for a loaded database"; fi

: > "${CALLS}"
rm -rf "${WORK}/subset"
echo "--- A loaded database, --force ---"
env DATA_DIR="${DATA}" SUBSET_DIR="${WORK}/subset" VOTERS=750 "${WORK}/bin/kind-load-data.sh" --force
grep -qx "load-data.sh DATA_DIR=${WORK}/subset NUM_PEOPLE=1000" "${CALLS}" || fail "--force didn't load the subset: $(cat "${CALLS}")"

: > "${CALLS}"
echo "--- The data folder isn't mounted ---"
if env DATA_DIR="${WORK}/missing" SUBSET_DIR="${WORK}/subset" VOTERS=0 "${WORK}/bin/kind-load-data.sh" > "${WORK}/out.txt" 2>&1; then
    fail "it succeeded without the data folder"
elif ! grep -q "is the data folder mounted" "${WORK}/out.txt"; then
    fail "it didn't say the data folder isn't mounted: $(cat "${WORK}/out.txt")"
fi
if [[ -s "${CALLS}" ]]; then fail "a loader ran without the data folder: $(cat "${CALLS}")"; fi

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failures" >&2
    exit 1
fi
echo "All kind-load-data.sh tests passed"
