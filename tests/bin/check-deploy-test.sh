#!/usr/bin/env bash

# Tests bin/check-deploy.sh's settings and Reloader checks: it passes on the repository's manifests, and fails when
# deploy/tracing no longer gives the workloads that read keys of the app's config ConfigMap a voters.pc-dae/settings
# annotation with each of them, or those that read the newrelic-key secret Reloader's annotation for it, so a change
# to either would not roll their pods, or when a workload has Reloader's annotation for the app's config ConfigMap,
# which would roll every app on any change to it, e.g. one image's tag. And its image tag check: it fails when an image's
# tag doesn't follow its own variable, or doesn't fall back to votersImageTag, so Flux image automation couldn't raise
# each image's tag. And its Spring apps' check: it fails when the kind cluster's voters-api or sim-api request the
# CPU they did before #60, or their startup probes allow 180s, as they did, or a CPU quantity isn't millicores, or
# when voters-api's memory limit is back to 768Mi, or 1000M, under 1Gi, sim-api's back to 512Mi, #55, #62, or a memory
# request is over its limit. Runs the check on a copy of deploy/ and debug/.
# Run by CI, see .github/workflows/ci.yaml
# Usage: tests/bin/check-deploy-test.sh. Needs kubectl, flux, kubeconform and yq
# The image tags are written with single quotes, they are Flux's variables, not the shell's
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

# deploy/tracing's patch with $1 removed, and what check-deploy.sh must then say
for case in 'votersNewRelic=${votersNewRelic:=}|from app-vars-voters, so its pod template'"'"'s voters.pc-dae/settings annotation needs' \
    'votersTickTraceRatio=${votersTickTraceRatio:=}|from app-vars-voters, so its pod template'"'"'s voters.pc-dae/settings annotation needs' \
    'secret.reloader.stakater.com/reload|reads the secret newrelic-key, so it needs the annotation secret.reloader.stakater.com/reload'; do
    patch="${case%%|*}"
    expected="${case#*|}"
    copy "${patch}"
    if "${WORK}/root/bin/check-deploy.sh" > "${WORK}/out" 2>&1; then
        fail "check-deploy.sh passes without deploy/tracing's ${patch} patch"
    elif ! grep -qF -- "${expected}" "${WORK}/out"; then
        fail "check-deploy.sh fails without deploy/tracing's ${patch} patch, but not for it: $(cat "${WORK}/out")"
    fi
done

# A key missing from a settings annotation, and Reloader's annotation for the app's config ConfigMap added back
for case in 'votersTracing=${votersTracing:=},votersTickTraceRatio=${votersTickTraceRatio:=}|votersTracing=${votersTracing:=}|reads votersTickTraceRatio from app-vars-voters, so its pod template'"'"'s voters.pc-dae/settings annotation needs' \
    'secret.reloader.stakater.com/reload: newrelic-key|secret.reloader.stakater.com/reload: newrelic-key
          configmap.reloader.stakater.com/reload: app-vars-${appName}|has Reloader'"'"'s configmap.reloader.stakater.com/reload annotation'; do
    IFS='|' read -r -d '' from to expected <<< "${case}" || true
    expected="${expected%$'\n'}"
    copy
    file="${WORK}/root/deploy/tracing/kustomization.yaml"
    content="$(< "${file}")"
    [[ "${content}" == *"${from}"* ]] || fail "deploy/tracing has no ${from}"
    printf '%s\n' "${content//"${from}"/"${to}"}" > "${file}"
    if "${WORK}/root/bin/check-deploy.sh" > "${WORK}/out" 2>&1; then
        fail "check-deploy.sh passes with deploy/tracing's ${from} changed to ${to}"
    elif ! grep -qF -- "${expected}" "${WORK}/out"; then
        fail "check-deploy.sh fails with deploy/tracing's ${from} changed to ${to}, but not for it: $(cat "${WORK}/out")"
    fi
done

# An image's tag, in a copy of the manifest, changed from following its own variable to one that doesn't
for case in \
    'deploy/sim/sim-api.yaml|${votersSimApiImageTag:=${votersImageTag:=0.0.1}}|${votersImageTag:=0.0.1}|voters-sim-api'"'"'s tag must be ${votersSimApiImageTag:=${votersImageTag:=0.0.1}}' \
    'deploy/api/voters-api.yaml|${votersApiImageTag:=${votersImageTag:=0.0.1}}|${votersApiImageTag:=0.0.1}|voters-api'"'"'s tag must fall back to votersImageTag'; do
    IFS='|' read -r file from to expected <<< "${case}"
    copy
    content="$(< "${WORK}/root/${file}")"
    [[ "${content}" == *"${from}"* ]] || fail "${file} has no ${from}"
    printf '%s\n' "${content//"${from}"/"${to}"}" > "${WORK}/root/${file}"
    if "${WORK}/root/bin/check-deploy.sh" > "${WORK}/out" 2>&1; then
        fail "check-deploy.sh passes with ${file}'s tag ${to}"
    elif ! grep -qF -- "${expected}" "${WORK}/out"; then
        fail "check-deploy.sh fails with ${file}'s tag ${to}, but not for it: $(cat "${WORK}/out")"
    fi
done

# The Spring apps' CPU request, startup probe or memory, in a copy of the manifest, back to what was killed on a busy node, #60
for case in \
    'deploy/kind/kustomization.yaml|value: 200m|value: 50m|voters-api requests 50m CPU, a JVM needs at least 100m' \
    'deploy/sim/sim-api.yaml|cpu: 100m|cpu: 0.05|sim-api requests 0.05 CPU, a JVM needs at least 100m' \
    'deploy/api/voters-api.yaml|failureThreshold: 60|failureThreshold: 36|voters-api'"'"'s startup probe allows 180 seconds' \
    'deploy/sim/sim-api.yaml|            periodSeconds: 5
            failureThreshold: 60|            periodSeconds: 5|sim-api'"'"'s startup probe allows 0 seconds' \
    'deploy/api/voters-api.yaml|memory: 1Gi|memory: 768Mi|voters-api'"'"'s memory limit is 768Mi, it needs at least 1024Mi' \
    'deploy/api/voters-api.yaml|memory: 1Gi|memory: 1000M|voters-api'"'"'s memory limit is 1000M, it needs at least 1024Mi' \
    'deploy/sim/sim-api.yaml|memory: 768Mi|memory: 512Mi|sim-api'"'"'s memory limit is 512Mi, it needs at least 768Mi' \
    'deploy/api/voters-api.yaml|memory: 512Mi|memory: 2Gi|voters-api'"'"'s memory request, 2Gi, must be set and no more than its limit, 1Gi'; do
    IFS='|' read -r -d '' file from to expected <<< "${case}" || true
    expected="${expected%$'\n'}"
    copy
    content="$(< "${WORK}/root/${file}")"
    [[ "${content}" == *"${from}"* ]] || fail "${file} has no ${from}"
    printf '%s\n' "${content//"${from}"/"${to}"}" > "${WORK}/root/${file}"
    if "${WORK}/root/bin/check-deploy.sh" > "${WORK}/out" 2>&1; then
        fail "check-deploy.sh passes with ${file}'s ${from} changed to ${to}"
    elif ! grep -qF -- "${expected}" "${WORK}/out"; then
        fail "check-deploy.sh fails with ${file}'s ${from} changed to ${to}, but not for it: $(cat "${WORK}/out")"
    fi
done

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} check-deploy test(s) failed" >&2
    exit 1
fi
echo "check-deploy tests passed"
