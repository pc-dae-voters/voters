#!/bin/sh

# Runs a Spring app's jar, the voters-api and voters-sim-api images' entrypoint, at /app/run-java.sh, with the New Relic
# Java agent when NEW_RELIC_AGENT_ENABLED is true, see newrelic/newrelic.yml. Without it the agent isn't loaded at all,
# as a loaded agent without a licence key logs an error. The heap is 75% of the container's memory limit.
# Usage: run-java.sh <jar> [<argument>...]
# Version: 1.0

set -eu

jar="${1:?usage: ${0} <jar> [<argument>...]}"
shift
agent="${NEW_RELIC_AGENT_JAR:-/app/newrelic/newrelic-agent.jar}"

case "${NEW_RELIC_AGENT_ENABLED:-false}" in
    true | TRUE | True)
        exec java "-javaagent:${agent}" -XX:MaxRAMPercentage=75 -jar "${jar}" "$@"
        ;;
esac
exec java -XX:MaxRAMPercentage=75 -jar "${jar}" "$@"
