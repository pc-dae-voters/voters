#!/usr/bin/env bash

# Tests bin/ci-version-check.sh in a scratch git repository with copies of the scripts and poms: that it passes an
# unchanged version when no image's files changed, and the next patch, minor or major release, and fails an image
# change without a new version, a version that skips or goes back, and simulator/api's version not matching. Run by
# CI, see .github/workflows/ci.yaml
# Usage: tests/bin/ci-version-check-test.sh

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

function set_version() {
    sed -i "/<artifactId>voters-api<\/artifactId>/{n;s:<version>.*</version>:<version>$1</version>:;}" voters-api/pom.xml
    sed -i "/<artifactId>sim-api<\/artifactId>/{n;s:<version>.*</version>:<version>${2:-$1}</version>:;}" simulator/api/pom.xml
}

# A repository at version 1.3.0, the base, and a branch for each case
mkdir "${WORK}/repo" && cd "${WORK}/repo"
git init -q -b main
git config user.email test@example.com
git config user.name test
mkdir -p bin voters-api simulator/api docs
cp "${ROOT_DIR}/bin/ci-version-check.sh" "${ROOT_DIR}/bin/ci-changes.sh" bin/
cp "${ROOT_DIR}/voters-api/pom.xml" voters-api/
cp "${ROOT_DIR}/simulator/api/pom.xml" simulator/api/
echo "readme" > docs/README.md
set_version 1.3.0
git add -A && git commit -q -m base
BASE="$(git rev-parse HEAD)"

# check <name> <want exit code> <version> [<sim-api version>] [<file to change>]
function check() {
    local name="$1" want="$2" version="$3" sim="${4:-}" file="${5:-}" got=0
    git checkout -q -B "case" "${BASE}"
    set_version "${version}" "${sim}"
    if [[ -n "${file}" ]]; then mkdir -p "$(dirname "${file}")" && echo "change" >> "${file}"; fi
    git add -A && git commit -q --allow-empty -m "${name}"
    bin/ci-version-check.sh "${BASE}" HEAD > "${WORK}/out" 2>&1 || got=$?
    if [[ "${got}" != "${want}" ]]; then
        fail "${name}: exit ${got}, want ${want}: $(cat "${WORK}/out")"
    fi
}

check "documentation only, same version" 0 1.3.0 "" docs/README.md
check "image change, same version" 1 1.3.0 "" newrelic/run-java.sh
check "Go change, same version" 1 1.3.0 "" go/main.go
check "image change, next patch" 0 1.3.1 "" newrelic/run-java.sh
check "image change, next minor" 0 1.4.0 "" go/main.go
check "image change, next major" 0 2.0.0 "" db/voters.sql
check "skips a patch" 1 1.3.2 "" newrelic/run-java.sh
check "minor without resetting the patch" 1 1.4.1 "" newrelic/run-java.sh
check "goes back" 1 1.2.9 "" newrelic/run-java.sh
check "not x.y.z" 1 1.3.1-rc1 "" newrelic/run-java.sh
check "sim-api's version differs" 1 1.3.1 1.3.0 newrelic/run-java.sh

# No base, a new branch's push: only the versions must match
got=0
bin/ci-version-check.sh 0000000000000000000000000000000000000000 HEAD > "${WORK}/out" 2>&1 || got=$?
if [[ "${got}" != 1 ]]; then fail "no base, sim-api's version differs: exit ${got}, want 1"; fi
git checkout -q "${BASE}"
got=0
bin/ci-version-check.sh 0000000000000000000000000000000000000000 HEAD > "${WORK}/out" 2>&1 || got=$?
if [[ "${got}" != 0 ]]; then fail "no base, versions match: exit ${got}, want 0: $(cat "${WORK}/out")"; fi

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failure(s)" >&2
    exit 1
fi
echo "ci-version-check: all tests passed"
