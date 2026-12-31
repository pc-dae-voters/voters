#!/usr/bin/env bash

# Tests every workflow job's runs-on, the runner scale set it runs on, with GitHub's own expression evaluator: the kind
# cluster's scale set when the RUNNER_PREFIX Actions variable is unset, empty or local, <prefix>-<that scale set> when it
# is set, e.g. aws, and the runner input or CLAUDE_AGENT_RUNNER when they are set, see bin/ci-runs-on/test.mjs and the
# README's Choosing the runners' cluster. Installs the test's npm packages, pinned by bin/ci-runs-on/package-lock.json, in a
# scratch directory. Needs node and npm.
# Usage: bin/ci-runs-on-test.sh
# Version: 1.0
# Also checks that only cd.yaml's images and release jobs run on the CD scale set, cd-pc-dae-voters-voters.

set -euo pipefail

ROOT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." &>/dev/null && pwd)"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

cp "${ROOT_DIR}/bin/ci-runs-on/package.json" "${ROOT_DIR}/bin/ci-runs-on/package-lock.json" \
    "${ROOT_DIR}/bin/ci-runs-on/test.mjs" "${work}/"
(cd "${work}" && npm ci --ignore-scripts --no-audit --no-fund --loglevel=error)
node "${work}/test.mjs" "${ROOT_DIR}"
