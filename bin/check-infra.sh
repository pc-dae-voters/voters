#!/usr/bin/env bash

# Checks the Terraform in infra/aws, which tofu-controller applies on the EKS cluster: that it is formatted, that each
# root module is valid, initialised without its S3 backend, and that the manager instance ignores new AMIs, as a new AMI
# would replace it in the middle of a data load, see infra/aws/mgr-vm/README.md. Run by CI, see .github/workflows/ci.yaml
# Usage: bin/check-infra.sh, with tofu on the PATH, or TOFU=<path to tofu>

set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)
INFRA_DIR="$(cd "${SCRIPT_DIR}/../infra/aws" && pwd)"
TOFU="${TOFU:-tofu}"
failures=0
# The modules share the providers, download them once
if [[ -z "${TF_PLUGIN_CACHE_DIR:-}" ]]; then
    TF_PLUGIN_CACHE_DIR="$(mktemp -d)"
    trap 'rm -rf "${TF_PLUGIN_CACHE_DIR}"' EXIT
fi
# Without a lock file, which isn't committed, tofu only uses the cache with this set
export TF_PLUGIN_CACHE_DIR TF_PLUGIN_CACHE_MAY_BREAK_DEPENDENCY_LOCK_FILE=true

echo "--- tofu fmt ---"
if ! "${TOFU}" fmt -recursive -check -diff "${INFRA_DIR}"; then
    echo "FAIL: infra/aws isn't formatted, run tofu fmt -recursive infra/aws" >&2
    failures=$((failures + 1))
fi

for module in vpc peering db data-volume mgr-vm; do
    echo "--- tofu validate ${module} ---"
    # The providers and modules go in a folder of their own, not the module's .terraform, and the lock file init
    # writes is ignored by git
    data_dir="$(mktemp -d)"
    if ! TF_DATA_DIR="${data_dir}" "${TOFU}" -chdir="${INFRA_DIR}/${module}" init -backend=false -input=false \
        -no-color > "${data_dir}/init.log" 2>&1; then
        cat "${data_dir}/init.log" >&2
        echo "FAIL: tofu init failed for ${module}" >&2
        failures=$((failures + 1))
    elif ! TF_DATA_DIR="${data_dir}" "${TOFU}" -chdir="${INFRA_DIR}/${module}" validate -no-color; then
        echo "FAIL: ${module} isn't valid" >&2
        failures=$((failures + 1))
    fi
    rm -rf "${data_dir}"
done

echo "--- The manager instance ignores new AMIs ---"
# The aws_instance "manager" block, up to the next resource
instance="$(sed -n '/^resource "aws_instance" "manager"/,/^resource /p' "${INFRA_DIR}/mgr-vm/main.tf")"
if ! grep -Eq '^[[:space:]]*ignore_changes[[:space:]]*=[[:space:]]*\[[^]]*\bami\b' <<< "${instance}"; then
    echo "FAIL: aws_instance.manager's lifecycle doesn't ignore_changes = [ami], a new AMI would replace it" >&2
    failures=$((failures + 1))
fi
if ! grep -Eq '^[[:space:]]*user_data_replace_on_change[[:space:]]*=[[:space:]]*true' <<< "${instance}"; then
    echo "FAIL: aws_instance.manager doesn't set user_data_replace_on_change = true, so cloud-init wouldn't run again" >&2
    failures=$((failures + 1))
fi

if [[ "${failures}" -gt 0 ]]; then
    echo "${failures} failure(s)" >&2
    exit 1
fi
echo "infra/aws is formatted and valid"
