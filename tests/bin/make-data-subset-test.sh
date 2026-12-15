#!/usr/bin/env bash

# Tests bin/make-data-subset.sh on a small sample data folder: the subset's files and contents, and that it fails
# when the data folder or options are wrong. Run by CI, see .github/workflows/ci.yaml
# Usage: tests/bin/make-data-subset-test.sh

set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
SUBSET_SCRIPT="$(cd "${SCRIPT_DIR}/../.." && pwd)/bin/make-data-subset.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
failures=0

function fail() {
    echo "FAIL: $*" >&2
    failures=$((failures + 1))
}

function expect_equal() {
    if [[ "$2" != "$3" ]]; then
        fail "$1: expected '$3', got '$2'"
    fi
}

# A data folder with 3 address files, postcodes in 2 constituencies, 25 of them in C2 that no address uses, and
# 1000 GB names
DATA="${WORK}/data"
mkdir -p "${DATA}/addresses" "${DATA}/names/data"
echo "short_code,name" > "${DATA}/parl_constituencies_2025.csv"
echo "C1,One" >> "${DATA}/parl_constituencies_2025.csv"
echo "C2,Two" >> "${DATA}/parl_constituencies_2025.csv"
echo "results" > "${DATA}/2024-results-by-constituency.csv"
{
    echo "postcode,short_code"
    for i in 1 2 3; do echo "AA${i} 1AA,C1"; done
    echo "TP1 1TP,C1"
    for i in $(seq 1 25); do echo "BB${i} 1BB,C2"; done
} > "${DATA}/postcodes_with_con.csv"
for i in 1 2 3; do
    # The address is quoted and has commas, the postcode is the last field, the files have Windows line endings
    printf '"%s, Street, Town",AA%s 1AA\r\n' "${i} High Street" "${i}" > "${DATA}/addresses/addresses-${i}.csv"
done
echo '{"addresses": {"home": {"postcode": "TP1 1TP"}}, "people": []}' > "${DATA}/test-people.json"
seq 1 1000 | sed 's/^/name/' > "${DATA}/names/data/GB.csv"
echo "other" > "${DATA}/names/data/FR.csv"

echo "--- A subset with 2 address files and one in 100 names ---"
"${SUBSET_SCRIPT}" --data-folder "${DATA}" --output "${WORK}/subset" --address-files 2 --names-sample 100
SUBSET="${WORK}/subset"
for file in parl_constituencies_2025.csv 2024-results-by-constituency.csv test-people.json \
    addresses/addresses-1.csv addresses/addresses-2.csv; do
    if ! cmp -s "${DATA}/${file}" "${SUBSET}/${file}"; then
        fail "${file} isn't a copy of the data folder's"
    fi
done
if [[ -e "${SUBSET}/addresses/addresses-3.csv" ]]; then fail "addresses-3.csv is in the subset"; fi
if [[ -e "${SUBSET}/names/data/FR.csv" ]]; then fail "FR.csv is in the subset"; fi
expect_equal "GB names" "$(wc -l < "${SUBSET}/names/data/GB.csv")" 10
expect_equal "first GB name" "$(head -1 "${SUBSET}/names/data/GB.csv")" name1
# The header, the addresses' postcodes, the test person's, then the first 20 in each constituency: C1's are all there
# already, AA3 is one of C1's 20, and 20 of C2's 25
postcodes="${SUBSET}/postcodes_with_con.csv"
expect_equal "postcodes header" "$(head -1 "${postcodes}")" "postcode,short_code"
expect_equal "C1 postcodes" "$(grep -c ',C1$' "${postcodes}")" 4
expect_equal "C2 postcodes" "$(grep -c ',C2$' "${postcodes}")" 20
grep -qx "TP1 1TP,C1" "${postcodes}" || fail "the test person's postcode isn't in the subset"
if grep -q "BB21 1BB" "${postcodes}"; then fail "more than 20 of C2's postcodes are in the subset"; fi

echo "--- No test people ---"
rm "${DATA}/test-people.json"
"${SUBSET_SCRIPT}" --data-folder "${DATA}" --output "${WORK}/no-test-people" --address-files 1
if [[ -e "${WORK}/no-test-people/test-people.json" ]]; then fail "test-people.json is in the subset"; fi
expect_equal "default names sample" "$(wc -l < "${WORK}/no-test-people/names/data/GB.csv")" 5

function expect_failure() {
    local name="$1"
    shift
    if "${SUBSET_SCRIPT}" "$@" > "${WORK}/out.txt" 2>&1; then
        fail "${name}: succeeded, expected it to fail"
    else
        echo "${name}: failed as expected: $(grep -v '^ ' "${WORK}/out.txt" | head -1)"
    fi
}

echo "--- Failures ---"
expect_failure "no options"
expect_failure "no output" --data-folder "${DATA}"
expect_failure "too many address files" --data-folder "${DATA}" --output "${WORK}/s1" --address-files 4
expect_failure "not a number" --data-folder "${DATA}" --output "${WORK}/s2" --names-sample x
expect_failure "zero" --data-folder "${DATA}" --output "${WORK}/s3" --address-files 0
expect_failure "output not empty" --data-folder "${DATA}" --output "${SUBSET}" --address-files 1
expect_failure "not the data folder" --data-folder "${WORK}" --output "${WORK}/s4"
expect_failure "unknown option" --data-folder "${DATA}" --output "${WORK}/s5" --bad

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failures" >&2
    exit 1
fi
echo "All make-data-subset.sh tests passed"
