#!/usr/bin/env bash

# Tests newrelic/run-java.sh, the voters-api and voters-sim-api images' entrypoint, with a stand-in for java that
# prints its arguments: that it loads the New Relic agent only when NEW_RELIC_AGENT_ENABLED is true, passes the app's
# arguments on, and fails without a jar. And checks newrelic/newrelic.yml: the agent is off unless enabled, logs to
# the container's output, as the pods' file systems are read only, and sends no SQL values, request parameters,
# tokens or logs. Run by CI, see .github/workflows/ci.yaml
# Usage: tests/bin/run-java-test.sh. Needs yq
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

mkdir -p "${WORK}/stubs"
printf '#!/bin/sh\necho "$*"\n' > "${WORK}/stubs/java"
chmod +x "${WORK}/stubs/java"
export PATH="${WORK}/stubs:${PATH}"
RUN="${ROOT_DIR}/newrelic/run-java.sh"
AGENT="-javaagent:/app/newrelic/newrelic-agent.jar"

function check() {
    local name="$1" enabled="$2" want="$3" got
    got="$(env -u NEW_RELIC_AGENT_ENABLED ${enabled:+NEW_RELIC_AGENT_ENABLED="${enabled}"} "${RUN}" /app/voters-api.jar --server.port=9090)"
    if [[ "${got}" != "${want}" ]]; then
        fail "${name}: ran java ${got}, want java ${want}"
    fi
}

check "unset" "" "-XX:MaxRAMPercentage=60 -jar /app/voters-api.jar --server.port=9090"
check "false" "false" "-XX:MaxRAMPercentage=60 -jar /app/voters-api.jar --server.port=9090"
check "true" "true" "${AGENT} -XX:MaxRAMPercentage=60 -jar /app/voters-api.jar --server.port=9090"
check "TRUE" "TRUE" "${AGENT} -XX:MaxRAMPercentage=60 -jar /app/voters-api.jar --server.port=9090"
check "yes isn't true" "yes" "-XX:MaxRAMPercentage=60 -jar /app/voters-api.jar --server.port=9090"
if "${RUN}" >/dev/null 2>&1; then
    fail "it ran without a jar"
fi

# The agent's configuration
CONFIG="${ROOT_DIR}/newrelic/newrelic.yml"
function setting() {
    yq -r ".common.$1" "${CONFIG}"
}
for want in "agent_enabled=false" "log_file_name=STDOUT" "transaction_tracer.record_sql=obfuscated" \
    "application_logging.forwarding.enabled=false" "browser_monitoring.auto_instrument=false" \
    "distributed_tracing.enabled=true" "opentelemetry.enabled=false" "license_key="; do
    key="${want%%=*}"
    if [[ "$(setting "${key}")" != "${want#*=}" ]]; then
        fail "newrelic.yml's ${key} is $(setting "${key}"), want ${want#*=}"
    fi
done
# Read first, as grep -q stopping at the first match would fail yq's write, and the pipeline, with pipefail
excludes="$(yq -r '.common.attributes.exclude[]' "${CONFIG}")"
for excluded in "request.parameters.*" "request.headers.authorization" "request.headers.cookie"; do
    if ! grep -qxF "${excluded}" <<< "${excludes}"; then
        fail "newrelic.yml's attributes.exclude doesn't have ${excluded}"
    fi
done
if [[ "$(yq -r '.production.agent_enabled' "${CONFIG}")" != "false" ]]; then
    fail "newrelic.yml's production environment, the agent's default, doesn't have the common settings"
fi

# The images run it, with the agent and its configuration where it looks for them
for dockerfile in voters-api/Dockerfile simulator/Dockerfile; do
    for want in "COPY newrelic/run-java.sh /app/run-java.sh" "COPY newrelic/newrelic.yml /app/newrelic/newrelic.yml" \
        "/app/newrelic/newrelic-agent.jar" 'ENTRYPOINT ["/app/run-java.sh", '; do
        if ! grep -qF "${want}" "${ROOT_DIR}/${dockerfile}"; then
            fail "${dockerfile} doesn't have ${want}"
        fi
    done
done
for file in newrelic/newrelic.yml newrelic/run-java.sh; do
    if ! grep -qxF "!${file}" "${ROOT_DIR}/.dockerignore"; then
        fail ".dockerignore leaves ${file} out of the images' build context"
    fi
done

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failed" >&2
    exit 1
fi
echo "run-java.sh and newrelic.yml: all passed"
