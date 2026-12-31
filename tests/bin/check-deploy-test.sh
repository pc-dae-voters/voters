#!/usr/bin/env bash

# Tests bin/check-deploy.sh's Reloader check: it passes on the repository's manifests, and fails when deploy/tracing
# no longer gives the workloads that read the app's config ConfigMap, or the newrelic-key secret, Reloader's
# annotation for it, so a change to either would not roll their pods. Runs the check on a copy of deploy/ and debug/.
# Run by CI, see .github/workflows/ci.yaml
# Usage: tests/bin/check-deploy-test.sh. Needs kubectl, flux, kubeconform and yq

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

# A copy of what the check reads, with deploy/tracing's patch for the annotation $1 removed
function copy() {
    rm -rf "${WORK}/root"
    mkdir -p "${WORK}/root/bin"
    cp "${ROOT_DIR}/bin/check-deploy.sh" "${WORK}/root/bin/"
    cp -r "${ROOT_DIR}/deploy" "${ROOT_DIR}/debug" "${WORK}/root/"
    if [[ -n "${1:-}" ]]; then
        ANNOTATION="$1" yq -i 'del(.patches[] | select(.patch | contains(strenv(ANNOTATION))))' \
            "${WORK}/root/deploy/tracing/kustomization.yaml"
    fi
}

copy
if ! "${WORK}/root/bin/check-deploy.sh" > "${WORK}/out" 2>&1; then
    fail "check-deploy.sh fails on the repository's manifests: $(cat "${WORK}/out")"
fi

for case in "configmap.reloader.stakater.com/reload|configmap app-vars-voters" \
    "secret.reloader.stakater.com/reload|secret newrelic-key"; do
    annotation="${case%%|*}"
    expected="${case#*|}"
    copy "${annotation}"
    if "${WORK}/root/bin/check-deploy.sh" > "${WORK}/out" 2>&1; then
        fail "check-deploy.sh passes without deploy/tracing's ${annotation} annotation"
    elif ! grep -q "reads the ${expected}, so it needs the annotation ${annotation}" "${WORK}/out"; then
        fail "check-deploy.sh fails without deploy/tracing's ${annotation} annotation, but not for it: $(cat "${WORK}/out")"
    fi
done

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} check-deploy test(s) failed" >&2
    exit 1
fi
echo "check-deploy tests passed"
