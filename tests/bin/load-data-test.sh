#!/usr/bin/env bash

# Tests bin/load-data.sh, with a stand-in for python3 that records the loaders it runs: that it runs them in order,
# that it adds the citizens' users right after the test people, so they can sign in while the slower steps run, and
# again last, for the citizens added since, and that it stops at the first loader that fails. Run by CI, see
# .github/workflows/ci.yaml
# Usage: tests/bin/load-data-test.sh
# The stand-in is written with single quotes, it expands its variables when it runs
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

# load-data.sh runs ../db/<loader> from its own folder, the stand-in python3 records each loader's name and fails the
# one named FAIL_AT
mkdir -p "${WORK}/bin" "${WORK}/stubs"
cp "${ROOT_DIR}/bin/load-data.sh" "${WORK}/bin/"
printf '#!/usr/bin/env bash\nname="$(basename "$1")"\necho "${name}" >> "${CALLS}"\n[[ "${name}" != "${FAIL_AT:-}" ]]\n' \
    > "${WORK}/stubs/python3"
chmod +x "${WORK}/stubs/python3"
export PATH="${WORK}/stubs:${PATH}" CALLS="${WORK}/calls.txt" PROJECT_ROOT="${WORK}" USE_VENV=false \
    DATA_DIR="${WORK}/data" NUM_PEOPLE=10

EXPECTED="load-constituencies.py
load-con-postcodes.py
load-names-from-csv.py
load-places.py
load-address-places.py
load-addresses.py
invent-addresses.py
load-synthetic-people.py
load-voters.py
load-test-people.py
load-users.py
top-up-constituencies.py
load-election-results.py
load-users.py"

echo "--- every loader, in order ---"
: > "${CALLS}"
if ! "${WORK}/bin/load-data.sh" > "${WORK}/out.txt" 2>&1; then
    fail "load-data.sh failed: $(cat "${WORK}/out.txt")"
fi
[[ "$(cat "${CALLS}")" == "${EXPECTED}" ]] || fail "the loaders ran in the wrong order: $(tr '\n' ' ' < "${CALLS}")"
grep -q "Data loading process completed" "${WORK}/out.txt" || fail "load-data.sh didn't say it completed"

echo "--- a loader fails ---"
: > "${CALLS}"
if FAIL_AT=top-up-constituencies.py "${WORK}/bin/load-data.sh" > "${WORK}/out.txt" 2>&1; then
    fail "load-data.sh succeeded when top-up-constituencies.py failed"
fi
[[ "$(tail -1 "${CALLS}")" == "top-up-constituencies.py" ]] \
    || fail "load-data.sh ran loaders after top-up-constituencies.py failed: $(tr '\n' ' ' < "${CALLS}")"
grep -q "Error: top-up-constituencies.py failed. Aborting." "${WORK}/out.txt" || fail "load-data.sh didn't say which loader failed"

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failure(s)" >&2
    exit 1
fi
echo "All load-data.sh tests passed"
